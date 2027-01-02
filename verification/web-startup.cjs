const { chromium } = require("playwright");
const assert = require("node:assert/strict");
const origin = "http://127.0.0.1:54331";
(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const width of [390, 1440]) {
      const page = await browser.newPage({
        viewport: { width, height: 900 },
        reducedMotion: "reduce",
        forcedColors: width === 390 ? "active" : "none",
      });
      let release;
      const hold = new Promise((resolve) => {
        release = resolve;
      });
      await page.route("**/*", async (route) => {
        const url = new URL(route.request().url());
        if (url.origin !== origin) return route.abort();
        if (url.pathname.startsWith("/api/"))
          return route.fulfill({ status: 401 });
        if (
          url.pathname.startsWith("/assets/index-") &&
          url.pathname.endsWith(".js")
        )
          await hold;
        return route.continue();
      });
      await page.goto(origin + "/sign-in", { waitUntil: "commit" });
      const frame = page.locator("#root .startup");
      await frame.waitFor();
      await page.waitForFunction(
        () =>
          Number(
            getComputedStyle(document.querySelector("#root .startup")).opacity,
          ) === 1,
      );
      assert.equal(
        await frame
          .locator("img")
          .evaluate((img) => img.complete && img.naturalWidth > 0),
        true,
      );
      assert.equal(
        await page.evaluate(() => document.documentElement.scrollWidth),
        width,
      );
      release();
      await page.locator("input[name=email]").waitFor();
      assert.equal(await frame.count(), 0);
      await page.close();
      const noScript = await browser.newPage({
        javaScriptEnabled: false,
        viewport: { width, height: 900 },
      });
      await noScript.goto(origin + "/sign-in");
      const message = noScript.locator("noscript .startup p");
      await message.waitFor({ timeout: 5000 });
      assert.match(await message.innerText(), /needs JavaScript/);
      assert.equal(
        await noScript.locator("#root > .startup").isVisible(),
        false,
      );
      await noScript.close();
      console.log(
        width + "px: slow startup frame, app replacement, no-script fallback",
      );
    }
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
