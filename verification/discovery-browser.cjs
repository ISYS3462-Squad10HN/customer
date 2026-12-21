const { chromium } = require('playwright');
const assert = require('node:assert/strict');
const origin = 'http://127.0.0.1:4329';
const provider = '01a1f640-bc00-7cf6-bcad-121d5cd73070';
const room = 'a6a60a92-6c40-31b0-82a3-6447946d55e1';
const stay =
  'cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15&adults=2&children=0&roomQuantity=1';
const search = '/search?city=Tokyo&country=JP&' + stay;
const detail = '/providers/' + provider + '/rooms/' + room + '?' + stay;
(async () => {
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const width of [390, 1440]) {
      const page = await browser.newPage({
        viewport: { width, height: 900 },
        reducedMotion: 'reduce',
        locale: 'en-US',
      });
      page.setDefaultTimeout(10000);
      await page.route('**/*', (r) =>
        r
          .request()
          .url()
          .startsWith(origin + '/')
          ? r.continue()
          : r.abort(),
      );
      const errors = [];
      page.on('pageerror', (e) => errors.push(e.message));
      for (const [name, path, selector] of [
        ['cold', detail, 'a[href^="/checkout?"]'],
        [
          'list',
          '/providers/' + provider + '/rooms?' + stay,
          'a[href*="/rooms/' + room + '"]',
        ],
        ['search', search, 'a[href*="' + provider + '/rooms"]'],
        ['empty', search + '&q=nomatchingname', 'text=No rooms found'],
        [
          'outage',
          '/search?city=Seoul&country=KR&cityCode=KR-SEL',
          'text=Retry search',
        ],
        ['home', '/', 'input[name="checkInDate"]'],
      ]) {
        await page.goto(origin + path);
        const el = page.locator(selector).first();
        await el.waitFor({ state: name === 'home' ? 'attached' : 'visible' });
        if (name === 'cold' || name === 'list' || name === 'search') {
          const target = new URL(await el.getAttribute('href'), origin);
          for (const [k, v] of new URLSearchParams(stay))
            assert.equal(target.searchParams.get(k), v, k);
          if (name === 'cold') {
            assert.equal(target.searchParams.get('providerId'), provider);
            assert.equal(target.searchParams.get('roomId'), room);
            await el.focus();
            assert.equal(
              await el.evaluate((e) => e === document.activeElement),
              true,
            );
          }
        }
        await page.evaluate(() => document.fonts.ready);
        assert.equal(
          await page.evaluate(
            () => document.documentElement.scrollWidth <= innerWidth,
          ),
          true,
          name,
        );
        if (process.env.ND_OUT)
          await page.screenshot({
            path:
              process.env.ND_OUT + '/discovery-' + width + '-' + name + '.png',
          });
        console.log(width, name, 'ok');
      }
      assert.deepEqual(errors, []);
      await page.close();
    }
    const page = await browser.newPage({
      viewport: { width: 390, height: 900 },
      reducedMotion: 'reduce',
    });
    page.setDefaultTimeout(15000);
    let calls = 0;
    await page.route('**/*', async (r) => {
      const loc = new URL(r.request().url());
      if (loc.origin !== origin) return r.abort();
      if (loc.pathname === '/api/providers/search' && ++calls === 1)
        return r.fulfill({
          status: 429,
          headers: { 'Retry-After': '2' },
          json: { code: 'RATE_LIMITED' },
        });
      return r.continue();
    });
    await page.goto(origin + search);
    const retry = page.getByRole('button', { name: 'Retry search' });
    await retry.waitFor();
    assert.equal(await retry.isDisabled(), true);
    await page.waitForFunction(
      () =>
        document.querySelector('.discovery-search-error button')?.disabled ===
        false,
    );
    assert.equal(calls, 1);
    await retry.focus();
    await page.keyboard.press('Enter');
    await page
      .locator('a[href*="' + provider + '/rooms"]')
      .first()
      .waitFor();
    assert.equal(calls, 2);
    console.log(
      'Synthetic 429: Retry disabled then enabled, no automatic replay, Enter triggered exactly one gateway search.',
    );
    await page.close();
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
