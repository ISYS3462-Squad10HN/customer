// Local UI fixture only. No signed account, partner, payment or mail traffic.
const assert = require('node:assert/strict');
const { chromium } = require('playwright');
const origin = 'http://127.0.0.1:4318';
const id = '0194e08c-8a21-7bd0-8c15-1e33cb4d2001';
const standard = {
  tier: 'STANDARD',
  status: 'ACTIVE',
  startedAt: null,
  validUntil: null,
};
const premium = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: '2026-12-01T00:00:00Z',
  validUntil: '2027-12-01T00:00:00Z',
};
const item = {
  notificationId: id,
  type: 'EVENT_ROOMS_SUGGESTED',
  read: false,
  createdAt: '2027-02-10T15:00:00Z',
  title: 'Seoul stays',
  event: {
    name: 'Seoul Spring Festival',
    city: 'Seoul',
    country: 'KR',
    cityCode: 'KR-SEL',
    startDate: '2027-04-12',
    endDate: '2027-04-18',
  },
  topProviders: ['River Hotel', 'Garden Hotel'].map((name, index) => ({
    providerId: id.slice(0, -1) + (index + 2),
    name,
    type: 'HOTEL',
    accommodationProviderName: 'Seoul stays',
    overallRating: 4.9 - index,
    pricePerNight: 72 + index,
    logoUrl: null,
  })),
};

async function run(browser, width) {
  const context = await browser.newContext({
    viewport: { width, height: 900 },
    serviceWorkers: 'block',
    reducedMotion: 'reduce',
  });
  const page = await context.newPage();
  page.setDefaultTimeout(12000);
  await page.clock.setFixedTime(new Date('2027-02-11T00:00:00Z'));
  await page.addInitScript(() =>
    localStorage.setItem('roomscanner:signed-in', '1'),
  );
  let account = standard;
  let reads = 0;
  let reconnected = false;
  let customer = 'owner';
  const errors = [];
  page.on('pageerror', (error) => errors.push(error.message));
  await context.route('**/*', (route) => {
    const request = route.request();
    const { origin: target, pathname } = new URL(request.url());
    if (target !== origin) return route.abort();
    if (!pathname.startsWith('/api/')) return route.continue();
    if (pathname === '/api/auth/tokens/refresh')
      return route.fulfill({
        json: {
          accessToken: 'fixture-' + customer,
          expiresInSeconds: 900,
          customer: { customerId: customer, role: 'CUSTOMER' },
        },
      });
    if (pathname === '/api/providers/search' && request.method() === 'GET')
      return route.fulfill({
        json: { items: [], hasMore: false, nextCursor: null },
      });
    if (
      request.method() !== 'GET' ||
      request.headers().authorization !== 'Bearer fixture-' + customer
    ) {
      errors.push(request.method() + ' ' + pathname);
      return route.abort();
    }
    if (pathname === '/api/memberships/me') {
      reads++;
      return account
        ? route.fulfill({ json: account })
        : route.fulfill({ status: 503 });
    }
    if (pathname === '/api/notifications/stream') {
      if (customer === 'owner' && request.headers()['last-event-id'] === id)
        reconnected = true;
      return route.fulfill({
        contentType: 'text/event-stream',
        body: 'id: ' + id + '\ndata: {}\n\n',
      });
    }
    if (pathname === '/api/notifications') {
      const rows = reconnected ? [{ ...item, topProviders: [] }] : [item, item];
      return route.fulfill({
        json: { items: customer === 'owner' ? rows : [], nextCursor: null },
      });
    }
    errors.push(pathname);
    return route.abort();
  });
  try {
    await page.goto(origin + '/account/premium');
    await page
      .getByText(/Standard membership/)
      .first()
      .waitFor();
    const initial = reads;
    account = premium;
    await page.evaluate(() => {
      for (const value of ['hidden', 'visible']) {
        Object.defineProperty(document, 'visibilityState', {
          value,
          configurable: true,
        });
        document.dispatchEvent(new Event('visibilitychange'));
      }
      delete document.visibilityState;
    });
    await page
      .getByText(/Premium valid until/)
      .first()
      .waitFor();
    assert.equal(reads, initial + 1);
    account = null;
    await page.evaluate(() => {
      window.dispatchEvent(
        new PageTransitionEvent('pagehide', { persisted: true }),
      );
      for (const value of ['hidden', 'visible']) {
        Object.defineProperty(document, 'visibilityState', {
          value,
          configurable: true,
        });
        document.dispatchEvent(new Event('visibilitychange'));
      }
      delete document.visibilityState;
    });
    assert.equal(reads, initial + 1);
    await page.evaluate(() =>
      window.dispatchEvent(
        new PageTransitionEvent('pageshow', { persisted: true }),
      ),
    );
    await page.getByText(/couldn’t load your membership/).waitFor();
    assert.equal(reads, initial + 2);
    account = premium;
    await page
      .getByRole('button', { name: 'Check membership status' })
      .press('Enter');
    await page
      .getByText(/Premium valid until/)
      .first()
      .waitFor();
    await page.goto(origin + '/inbox');
    const link = page.getByRole('link', {
      name: /Search all accommodation in Seoul/,
    });
    await link.waitFor();
    assert.deepEqual(await page.locator('article h4').allTextContents(), [
      'River Hotel',
      'Garden Hotel',
    ]);
    assert.ok(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
    );
    await page.getByText(/No providers were available/).waitFor();
    assert.ok(reconnected);
    assert.equal(await link.count(), 1);
    await link.press('Enter');
    await page.waitForURL(origin + '/search?**');
    assert.deepEqual(Object.fromEntries(new URL(page.url()).searchParams), {
      city: 'Seoul',
      country: 'KR',
      cityCode: 'KR-SEL',
    });
    customer = 'other';
    await page.goto(origin + '/inbox');
    await page.getByText('No event suggestions yet.').waitFor();
    assert.equal(await link.count(), 0);
    assert.deepEqual(errors, []);
    console.log(
      width,
      'Premium return, retry, Inbox reconnect, city link and empty second account passed',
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
    for (const width of [390, 1440]) await run(browser, width);
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
