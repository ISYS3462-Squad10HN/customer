const { chromium } = require("playwright");
const assert = require("node:assert/strict");

// Run against the disposable local web build only. Do not contact real owners.
const origin = "http://127.0.0.1:4329";
(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const width of [320, 390, 768, 1440]) {
      const page = await browser.newPage({
        viewport: { width, height: 844 },
        reducedMotion: "reduce",
      });
      try {
        await page.route("**/*", (route) => {
          const url = new URL(route.request().url());
          if (url.origin !== origin) return route.abort();
          if (url.pathname.startsWith("/api/"))
            return route.fulfill({ status: 401 });
          return route.continue();
        });
        await page.goto(origin);
        const trigger = page.getByRole("button", { name: /^Check-in/ }).first();
        await trigger.focus();
        await page.keyboard.press("Enter");
        const dialog = page.getByRole("dialog", { name: "Choose your stay" });
        await dialog.waitFor();
        const day = dialog.locator(".range-grid button:focus");
        const before = await day.getAttribute("data-date");
        await page.keyboard.press("ArrowRight");
        assert.notEqual(
          await day.getAttribute("data-date"),
          before,
          "date keyboard focus moved",
        );
        const dimensions = await dialog.evaluate((el) => ({
          controls: [...el.querySelectorAll("button")]
            .filter((b) => !b.disabled)
            .map((b) => {
              const { width, height } = b.getBoundingClientRect();
              return {
                width,
                height,
                label: b.getAttribute("aria-label") || b.textContent.trim(),
              };
            }),
          fits:
            el.scrollWidth <= el.clientWidth &&
            document.documentElement.scrollWidth <= innerWidth,
        }));
        assert.ok(dimensions.controls.length > 1);
        for (const c of dimensions.controls)
          assert.ok(
            c.width >= 44 && c.height >= 44,
            width + ": " + JSON.stringify(c),
          );
        assert.ok(dimensions.fits, width + ": no horizontal overflow");
        await page.keyboard.press("Escape");
        assert.equal(
          await trigger.evaluate((el) => el === document.activeElement),
          true,
        );
        console.log(
          width +
            " CSS px: targets, reflow, arrows, Escape and focus return passed",
        );
      } finally {
        await page.close();
      }
    }
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error.message);
  process.exitCode = 1;
});
