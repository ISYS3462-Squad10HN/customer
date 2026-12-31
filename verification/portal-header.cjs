// Run against a disposable local web build, not a deployment.
const { chromium } = require("playwright");
const assert = require("node:assert/strict");

const origin = "http://127.0.0.1:4329";
const names = ["Search", "Trips", "Events", "Inbox", "Account"];

async function checkLayout(header) {
  const layout = await header.evaluate((element) => {
    const links = [...element.querySelectorAll("nav a")];
    return {
      viewport: innerWidth,
      page: document.documentElement.scrollWidth,
      targets: links.map((link) => {
        const { x, y, width, height } = link.getBoundingClientRect();
        const label = link.querySelector(".portal-nav__label");
        const bounds = label.getBoundingClientRect();
        return {
          x,
          y,
          width,
          height,
          label: label.textContent,
          labelFits:
            bounds.left >= x - 1 &&
            bounds.right <= x + width + 1 &&
            label.scrollWidth <= label.clientWidth + 1,
          // Normal text at these widths must fit without splitting a word.
          singleLine:
            label.getBoundingClientRect().height <=
            parseFloat(getComputedStyle(label).lineHeight) + 1,
        };
      }),
    };
  });
  assert.ok(layout.page <= layout.viewport, JSON.stringify(layout));
  assert.equal(layout.targets.length, names.length);
  assert.equal(new Set(layout.targets.map(({ y }) => y)).size, 1);
  for (const target of layout.targets) {
    assert.ok(
      target.width >= 44 &&
        target.height >= 44 &&
        target.x >= 0 &&
        target.x + target.width <= layout.viewport &&
        target.labelFits &&
        target.singleLine,
      JSON.stringify(target),
    );
  }
}

async function checkIndicator(header, link) {
  const active = await link.boundingBox();
  const indicator = await header.locator(".rs-tabs__indicator").boundingBox();
  assert.ok(
    active &&
      indicator &&
      indicator.x >= active.x &&
      indicator.x + indicator.width <= active.x + active.width &&
      indicator.y >= active.y &&
      indicator.y + indicator.height <= active.y + active.height &&
      indicator.width > 0,
    "The active accent stays inside its current link",
  );
  assert.ok(
    await link.evaluate(
      (element, point) =>
        element.contains(document.elementFromPoint(point.x, point.y)),
      {
        x: indicator.x + indicator.width / 2,
        y: indicator.y + indicator.height / 2,
      },
    ),
    "The accent does not intercept pointer activation",
  );
}

function mockRequests(page, state) {
  return page.route("**/*", (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== origin) return route.abort();
    if (!url.pathname.startsWith("/api/")) return route.continue();
    if (state.signedIn) {
      if (url.pathname === "/api/auth/tokens/refresh")
        return route.fulfill({
          json: {
            accessToken: "SYNTHETIC",
            tokenType: "Bearer",
            expiresInSeconds: 900,
            customer: { customerId: "fixture", role: "CUSTOMER", email: null },
          },
        });
      if (url.pathname === "/api/memberships/me")
        return route.fulfill({
          json: {
            tier: "STANDARD",
            status: "ACTIVE",
            startedAt: null,
            validUntil: null,
          },
        });
      if (url.pathname === "/api/notifications/stream")
        return route.fulfill({ status: 503 });
      if (url.pathname === "/api/notifications") {
        if (state.failed) return route.fulfill({ status: 503 });
        const start = Number(url.searchParams.get("cursor") || 0);
        const next = Math.min(start + 50, 123);
        return route.fulfill({
          json: {
            items: Array.from({ length: next - start }, (_, i) => ({
              notificationId:
                "019af234-5100-7000-8d00-" +
                (start + i).toString(16).padStart(12, "0"),
              type: "BOOKING_CONFIRMED",
              title: "Synthetic booking confirmed",
              createdAt: "2026-12-31T00:00:00Z",
              read: false,
            })),
            nextCursor: next < 123 ? String(next) : null,
          },
        });
      }
    }
    return route.fulfill({ status: 401 });
  });
}

async function checkFocus(page, expected) {
  const focused = await page.evaluate(() => ({
    text:
      document.activeElement.getAttribute("aria-label") ||
      document.activeElement.textContent.trim(),
    outline: getComputedStyle(document.activeElement).outlineStyle,
  }));
  assert.equal(focused.text, expected);
  assert.equal(focused.outline, "solid");
}

async function verify(browser, width, forcedColors = "none") {
  const page = await browser.newPage({
    viewport: { width, height: 900 },
    reducedMotion: "reduce",
    forcedColors,
  });
  const state = { signedIn: false, failed: true };
  try {
    await mockRequests(page, state);
    await page.goto(origin);
    await page.locator("main h1").waitFor();
    await page.evaluate(() => document.fonts.ready);
    const header = page.locator("header.portal-header");
    const nav = header.getByRole("navigation", { name: "Primary" });
    const search = nav.getByRole("link", { name: "Search", exact: true });
    const account = nav.getByRole("link", { name: "Account", exact: true });
    assert.equal(await search.getAttribute("aria-current"), "location");
    await checkLayout(header);
    await checkIndicator(header, search);
    // Native tab order, visible focus and the existing skip link.
    for (const name of ["Skip to main content", "RoomScanner home", ...names]) {
      await page.keyboard.press("Tab");
      await checkFocus(page, name);
    }
    await page.getByRole("link", { name: "Skip to main content" }).focus();
    await page.keyboard.press("Enter");
    assert.equal(
      await page.evaluate(() => document.activeElement.id),
      "portal-content",
    );
    await search.focus();
    await page.keyboard.press("Enter");
    await page.waitForURL(origin + "/search");
    assert.equal(await search.getAttribute("aria-current"), "page");
    assert.equal(
      await page.evaluate(() => document.activeElement.id),
      "portal-content",
    );
    await checkLayout(header);
    await account.focus();
    await page.keyboard.press("Enter");
    await page.waitForURL(/\/sign-in/);
    assert.equal(await account.getAttribute("aria-current"), "location");

    // Real portal shell, synthetic session and paged Inbox. No real notifications.
    state.signedIn = true;
    await page.evaluate(() =>
      localStorage.setItem("roomscanner:signed-in", "1"),
    );
    await page.goto(origin + "/inbox");
    const retry = page.getByRole("button", { name: "Try again", exact: true });
    await retry.waitFor();
    assert.equal(await header.locator(".portal-nav__badge").count(), 0);
    state.failed = false;
    await retry.focus();
    await page.keyboard.press("Enter");
    const inbox = nav.getByRole("link", { name: "Inbox 123 new", exact: true });
    await inbox.waitFor();
    assert.equal(
      await inbox.locator(".portal-nav__badge [aria-hidden]").textContent(),
      "99+",
    );
    assert.equal(await inbox.getAttribute("aria-current"), "page");
    await checkLayout(header);
    await checkIndicator(header, inbox);
    await account.focus();
    await page.keyboard.press("Enter");
    await page.waitForURL(origin + "/account");
    assert.equal(await account.getAttribute("aria-current"), "page");
    assert.equal(await inbox.count(), 1);
    await checkLayout(header);
    await checkIndicator(header, account);
    if (width === 320) {
      // A reserved scrollbar narrows the available rail even at 320 CSS px.
      // Check the widest active label after real SPA navigation.
      await page.addStyleTag({ content: "html { scrollbar-gutter: stable; }" });
      await page.evaluate(
        () =>
          new Promise((resolve) =>
            requestAnimationFrame(() => requestAnimationFrame(resolve)),
          ),
      );
      await checkLayout(header);
      await checkIndicator(header, account);
    }
    if (forcedColors === "active") {
      assert.ok(await header.locator(".portal-brand span").isVisible());
      assert.equal(
        await account.evaluate((link) => getComputedStyle(link).borderColor),
        await account.evaluate((link) => getComputedStyle(link).color),
      );
    }
    console.log(
      width +
        " CSS px, forced colors " +
        forcedColors +
        ": keyboard, focus, reflow, active link and Inbox count/recovery passed",
    );
  } finally {
    await page.close();
  }
}

(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const width of [320, 390, 768, 833, 897, 1440])
      await verify(browser, width);
    await verify(browser, 320, "active");
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
