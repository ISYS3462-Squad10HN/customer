// Run with Playwright's chromium client and a production build in apps/web/dist.
const assert = require("node:assert/strict");
const fs = require("node:fs/promises");
const path = require("node:path");
const { chromium } = require("playwright-core");
const dist = path.join(__dirname, "../apps/web/dist");
const origin = "http://127.0.0.1:4329";
const bookingId = "019af234-5100-7000-8d00-000000000002";
const paymentId = "019af234-5100-7000-8d00-000000000003";
const customerId = "019af234-5100-7000-8d00-000000000004";
const booking = {
  bookingId,
  paymentId,
  providerId: customerId,
  roomId: "019af234-5100-7000-8d00-000000000005",
  providerName: "Fixture hotel",
  checkInDate: "2027-01-01",
  checkOutDate: "2027-01-02",
  roomQuantity: 1,
  adults: 1,
  children: 0,
  currency: "JPY",
  amountMinor: 7000,
  paymentStatus: "CAPTURED",
};

async function check(browser, width) {
  const context = await browser.newContext({
    viewport: { width, height: 850 },
    reducedMotion: "reduce",
  });
  try {
    let writes = 0;
    let status = "CONFIRMED";
    await context.addInitScript(() =>
      localStorage.setItem("roomscanner:signed-in", "1"),
    );
    await context.route("**/*", async (route) => {
      const url = new URL(route.request().url());
      if (url.origin !== origin) return route.abort();
      if (url.pathname === "/api/auth/tokens/refresh")
        return route.fulfill({
          json: {
            accessToken: "synthetic-browser-session",
            expiresInSeconds: 900,
            tokenType: "Bearer",
            customer: { customerId, role: "CUSTOMER" },
          },
        });
      if (url.pathname.startsWith("/api/")) {
        if (
          route.request().headers().authorization !==
          "Bearer synthetic-browser-session"
        )
          return route.fulfill({ status: 401 });
        if (url.pathname === "/api/bookings/" + bookingId)
          return route.fulfill({ json: { ...booking, status } });
        if (
          url.pathname ===
            "/api/bookings/" + bookingId + "/cancellation-requests" &&
          route.request().method() === "POST"
        ) {
          assert.ok(route.request().headers()["idempotency-key"]);
          assert.equal(route.request().postData(), "{}");
          writes++;
          return route.fulfill({
            status: 202,
            json: { bookingId, status: "CANCELLATION_REQUESTED" },
          });
        }
        if (url.pathname === "/api/payments/" + paymentId)
          return route.fulfill({
            json: {
              ...booking,
              purpose: "BOOKING",
              status: "REFUNDED",
              refundedAmountMinor: booking.amountMinor,
            },
          });
        return route.fulfill({ status: 503 });
      }
      if (route.request().isNavigationRequest())
        return route.fulfill({
          path: path.join(dist, "index.html"),
          contentType: "text/html",
        });
      if (/^\/(?:assets|brand)\/[A-Za-z0-9._-]+$/.test(url.pathname))
        return route.fulfill({ path: path.join(dist, url.pathname.slice(1)) });
      return route.fulfill({ status: 404 });
    });
    const page = await context.newPage();
    await page.goto(origin + "/trips/" + bookingId);
    const button = page.getByRole("button", {
      name: "Request cancellation",
      exact: true,
    });
    await button.focus();
    await page.keyboard.press("Enter");
    const dialog = page.getByRole("dialog");
    await dialog.waitFor();
    await page.keyboard.press("Escape");
    await dialog.waitFor({ state: "hidden" });
    assert.equal(
      await button.evaluate((el) => document.activeElement === el),
      true,
    );
    assert.equal(writes, 0);
    await page.keyboard.press("Enter");
    const send = dialog.getByRole("button", { name: "Send request" });
    await send.focus();
    await page.keyboard.press("Enter");
    await page
      .getByText(/Cancellation requested\. Check your booking/)
      .waitFor();
    await page.reload();
    await page
      .getByText(/Cancellation requested\. Check your booking/)
      .waitFor();
    assert.equal(await button.count(), 0);
    status = "CANCELLED_BY_CUSTOMER";
    await page.getByRole("button", { name: "Refresh order status" }).click();
    await page.getByText("Cancelled by customer", { exact: true }).waitFor();
    await page.getByText("Refunded", { exact: true }).waitFor();
    assert.equal(writes, 1);
    await page
      .locator("img")
      .evaluateAll((images) =>
        Promise.all(images.map((image) => image.decode())),
      );
    if (process.env.OWNED_TRIPS_SCREENSHOTS) {
      await fs.mkdir(process.env.OWNED_TRIPS_SCREENSHOTS, { recursive: true });
      await page.screenshot({
        path: path.join(
          process.env.OWNED_TRIPS_SCREENSHOTS,
          "trips-" + width + ".png",
        ),
        fullPage: true,
      });
    }
    console.log(
      width +
        "px: keyboard dismissal, submission, reload, cancellation and refund passed",
    );
  } finally {
    await context.close();
  }
}
(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    console.log("Chromium " + browser.version());
    for (const width of [390, 1440]) await check(browser, width);
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
