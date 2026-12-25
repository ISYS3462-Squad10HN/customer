// Verify the served browser UI against independent release evidence. See apps/web/CONTEXT.md.
const { chromium } = require('playwright');
const assert = require('node:assert/strict');

async function verify(origin, tag, revision, published) {
  const base = new URL(origin);
  assert.ok(
    (base.protocol === 'https:' ||
      (base.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(base.hostname))) &&
      base.href === base.origin + '/',
    'Expected an HTTPS or loopback origin without credentials, path or query',
  );
  assert.match(tag, /^web\/v(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)$/);
  assert.match(revision, /^[0-9a-f]{40}$/);
  assert.match(published, /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$/);
  assert.equal(new Date(published).toISOString(), published.replace('Z', '.000Z'));
  const version = tag.slice(4);
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const width of [390, 1440]) {
      const page = await browser.newPage({
        viewport: { width, height: 900 },
        reducedMotion: 'reduce',
        timezoneId: 'America/Los_Angeles',
        serviceWorkers: 'block',
      });
      page.setDefaultTimeout(10000);
      const response = await page.goto(base.origin + '/releases');
      assert.equal(response.status(), 200);
      assert.equal(page.url(), base.origin + '/releases');
      const heading = page.getByRole('heading', { level: 1, name: 'Release history' });
      await heading.waitFor();
      const footer = page.locator('.portal-footer__version');
      assert.equal(await footer.locator('span').innerText(), 'Web ' + version);
      assert.equal(await footer.locator('a').getAttribute('href'), '/releases');
      assert.equal(await page.locator('.web-build code').innerText(), revision.slice(0, 8));
      const entries = page.locator('ol[aria-label="Web releases"] li');
      const versions = await entries.locator('strong').allTextContents();
      assert.ok(versions.length <= 10);
      assert.equal(new Set(versions).size, versions.length);
      assert.equal(versions[0], version);
      assert.equal(await entries.first().locator('time').getAttribute('datetime'), published.slice(0, 10));
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
      console.log(width, tag, revision.slice(0, 8), published.slice(0, 10), 'verified');
      await page.close();
    }
  } finally {
    await browser.close();
  }
}

verify(...process.argv.slice(2)).catch(() => {
  console.error('Web release check failed. Check the origin, tag, source SHA, publication time and served page.');
  process.exitCode = 1;
});
