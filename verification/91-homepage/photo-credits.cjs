const assert = require("node:assert/strict");
const { readFileSync } = require("node:fs");
const { createServer } = require("node:http");
const { resolve } = require("node:path");
const { chromium } = require("playwright");

const root = resolve(__dirname, "../..");
const pagePath = "/discovery/photo-credits.html";
const stylePath = "/discovery/photo-credits.css";
const files = new Map([
  [pagePath, "text/html; charset=utf-8"],
  [stylePath, "text/css; charset=utf-8"],
]);

async function check() {
  const browser = await chromium.launch({
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const config of ["testing.conf", "https.conf.template"]) {
      const nginx = readFileSync(resolve(root, "infra/nginx", config), "utf8");
      const policy = nginx.match(
        /add_header Content-Security-Policy "([^"]+)"/,
      )?.[1];
      assert.ok(policy, `Missing CSP in ${config}`);
      const server = createServer((request, response) => {
        const mime = files.get(request.url);
        if (!mime) return response.writeHead(404).end();
        let body;
        try {
          body = readFileSync(
            resolve(root, "apps/web/dist", "." + request.url),
          );
        } catch (error) {
          if (error.code !== "ENOENT") throw error;
          return response.writeHead(404).end();
        }
        response
          .writeHead(200, {
            "Content-Type": mime,
            "Content-Security-Policy": policy,
          })
          .end(body);
      });
      await new Promise((ready) => server.listen(0, "127.0.0.1", ready));
      try {
        const url = `http://127.0.0.1:${server.address().port}`;
        for (const width of [320, 1440]) {
          const page = await browser.newPage({
            viewport: { width, height: 900 },
          });
          try {
            await page.addInitScript(() => {
              window.policyViolations = [];
              document.addEventListener("securitypolicyviolation", (event) => {
                window.policyViolations.push(event.violatedDirective);
              });
            });
            assert.equal((await page.goto(url + pagePath)).status(), 200);
            assert.deepEqual(
              await page.evaluate(() => window.policyViolations),
              [],
            );
            assert.ok(
              await page.evaluate(
                (path) =>
                  [...document.styleSheets].some(
                    (sheet) => sheet.href === location.origin + path,
                  ),
                stylePath,
              ),
            );
            await page.keyboard.press("Tab");
            const back = page.getByRole("link", {
              name: /Back to RoomScanner/,
            });
            assert.ok(
              await back.evaluate((link) => link === document.activeElement),
            );
            assert.ok((await back.boundingBox()).height >= 44);
            assert.equal(
              await page.evaluate(() => document.documentElement.scrollWidth),
              width,
            );
          } finally {
            await page.close();
          }
        }
        console.log(
          `${config}: stylesheet, keyboard focus, link size and reflow passed at 320 and 1440 px`,
        );
      } finally {
        await new Promise((closed, reject) =>
          server.close((error) => (error ? reject(error) : closed())),
        );
      }
    }
  } finally {
    await browser.close();
  }
}

check().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
