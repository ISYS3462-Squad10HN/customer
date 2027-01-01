const { chromium } = require('playwright-core');
const assert = require('node:assert/strict');

const origin = 'http://127.0.0.1:4330';
const providerId = '01a1f640-bc00-7cf6-bcad-121d5cd73071';
const roomId = '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9';
const branchId = '01a1f640-bc00-7cf6-bcad-121d5cd73072';
const providerName = 'Bangkok Riverside Hotel';
const hotel = '/providers/' + providerId + '/rooms';
const room = hotel + '/' + roomId;
const stay = 'cityCode=TH-BKK&checkInDate=2026-12-12&checkOutDate=2026-12-15&roomQuantity=6&adults=6';
const rating = {
  overallAverage: 4.5,
  reviewCount: 40,
  asOf: '2027-01-01T14:20:00Z',
  missingSources: ['SQUAD-10'],
};
const listing = {
  roomId,
  branchId,
  roomName: 'Twin Room',
  roomType: 'SINGLE_TWIN_BED',
  stockBasis: 'CATALOGUE',
  listedQuantity: 4,
  pricePerNight: 58,
  amenities: [],
  images: [],
  discountPolicy: null,
};

(async () => {
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const width of [320, 390, 1440]) {
      const page = await browser.newPage({
        viewport: { width, height: 875 },
        reducedMotion: 'reduce',
        locale: 'en-GB',
      });
      page.setDefaultTimeout(12000);
      const errors = [];
      const unexpected = [];
      page.on('pageerror', (error) => errors.push(error.message));
      let hotelResponse = { providerId, category: 'HOTEL', providerName, rating, rooms: [listing] };
      let hotelStatus = 200;
      await page.route('**/*', async (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin !== origin) return route.abort();
        if (request.method() !== 'GET') {
          unexpected.push(request.method() + ' ' + url.pathname);
          return route.abort();
        }
        if (url.pathname === '/api/providers/search') {
          return route.fulfill({
            json: {
              hasMore: false,
              nextCursor: null,
              items: [{
                providerId,
                providerName,
                category: 'HOTEL',
                sourceSquadId: 'SQUAD-9',
                city: 'Bangkok',
                cityCode: 'TH-BKK',
                country: 'TH',
                offeredRoomTypes: ['SINGLE_TWIN_BED'],
                stockBasis: 'CATALOGUE',
                listedRoomCount: 4,
                startingPricePerNight: 58,
                rating,
              }],
            },
          });
        }
        if (url.pathname === '/api' + hotel || url.pathname === '/api' + room) {
          if (url.search !== '?cityCode=TH-BKK')
            unexpected.push('Shared lookup forwarded ' + url.search);
          if (url.pathname === '/api' + hotel)
            return route.fulfill({ status: hotelStatus, json: hotelResponse });
          return route.fulfill({ json: listing });
        }
        if (url.pathname.startsWith('/api/')) {
          // Signed-out shell session probes have no account in this fixture.
          if (!['/api/customers/me', '/api/auth/tokens/refresh'].includes(url.pathname))
            unexpected.push(url.pathname);
          return route.fulfill({ status: 401, body: '' });
        }
        return route.continue();
      });

      async function fits() {
        await page.evaluate(() => document.fonts.ready);
        assert.equal(
          await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
          true,
          'no horizontal scroll at ' + width,
        );
      }

      // Actual search navigation through a registered market.
      await page.goto(origin + '/search?city=Bangkok&country=TH&cityCode=TH-BKK');
      const open = page.getByRole('link', { name: 'View rooms at ' + providerName });
      await open.waitFor();
      await page.getByText('4.5 out of 5').waitFor();
      await fits();
      await open.focus();
      await page.keyboard.press('Enter');
      await page.getByRole('heading', { name: providerName, exact: true }).waitFor();
      await page.getByText('Some ratings are unavailable.', { exact: false }).waitFor();
      const roomLink = page.getByRole('link', { name: 'View details for Twin Room' });
      const link = new URL(await roomLink.getAttribute('href'), origin);
      assert.equal(link.pathname, room);
      assert.equal(link.searchParams.get('branchId'), branchId);
      assert.equal(link.searchParams.get('cityCode'), 'TH-BKK');
      assert.equal(await page.locator('#hotel-reviews').count(), 0);
      await fits();

      // Cold expired stay links remain catalogue-only and never start checkout.
      await page.goto(origin + room + '?' + stay + '&branchId=' + branchId);
      await page.getByRole('heading', { name: 'Twin Room', exact: true }).waitFor();
      assert.equal(await page.getByRole('link', { name: 'Continue to checkout' }).count(), 0);
      assert.equal(await page.getByRole('button', { name: 'Choose dates' }).count(), 0);
      assert.equal(await page.locator('.stay-period, .stay-party').count(), 0);
      await page.getByText('Booking for shared listings is not available here yet.').waitFor();
      await fits();

      // Contract-gated legacy and inconsistent optional rating never suppress rooms.
      hotelResponse = { ...hotelResponse, rating: { ...rating, reviewCount: 0 } };
      await page.goto(origin + hotel + '?' + stay);
      await roomLink.waitFor();
      assert.equal(await page.locator('#hotel-rating').count(), 0);
      assert.equal(await page.getByText('No reviews yet.').count(), 0);

      // A failed catalogue read offers keyboard retry with the same property.
      hotelStatus = 503;
      await page.reload();
      const retry = page.getByRole('button', { name: 'Retry room list' });
      await retry.waitFor();
      await retry.focus();
      hotelStatus = 200;
      await page.keyboard.press('Enter');
      await roomLink.waitFor();
      assert.equal(await page.getByRole('heading', { name: providerName, exact: true }).count(), 1);
      await fits();
      assert.deepEqual(unexpected, []);
      assert.deepEqual(errors, []);
      console.log(width + 'px: search, hotel, cold room, optional rating and retry passed');
      await page.close();
    }
  } finally {
    await browser.close();
  }
})().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
