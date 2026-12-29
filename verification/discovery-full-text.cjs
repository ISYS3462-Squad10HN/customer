// Run only against the loopback Customer #104 rehearsal in discovery-full-text.md.
const assert = require('node:assert/strict');
const { setTimeout: delay } = require('node:timers/promises');
const { chromium } = require('playwright');

const origin = 'http://127.0.0.1:4329';
const gateway = 'http://127.0.0.1:18430';
const mode = 'FULL_TEXT_V1';
const terms = 'SINGLE   Bed, Free Wi-Fi / WiFi Homestay single bed';
const outage = 'Ranked fixture outage';
const providers = [
  ['00000000-0000-4000-8000-000000000103', 'Ranked Zelkova Homestay'],
  ['00000000-0000-4000-8000-000000000101', 'Ranked Alder Hotel'],
  ['00000000-0000-4000-8000-000000000102', 'Ranked Cedar Homestay'],
];
const stay = {
  cityCode: 'JP-TYO',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-13',
  roomQuantity: '1',
  adults: '2',
  children: '0',
};
const tokyo = { city: 'Tokyo', country: 'JP', ...stay };
const exactTokyo = { ...tokyo, q: 'Tokyo Bay Hotel' };
const ranked = { ...tokyo, q: terms, matchMode: mode };
const filters = { roomTypes: 'SINGLE_TWIN_BED', amenities: 'FREE_WIFI' };
const soldOut = { ...ranked, ...filters, checkOutDate: '2027-01-14' };

function searchUrl(base, params) {
  return base + '?' + new URLSearchParams(params);
}

async function get(params, expectedStatus) {
  const response = await fetch(
    searchUrl(gateway + '/api/providers/search', params),
    {
      redirect: 'error',
      signal: AbortSignal.timeout(10000),
    },
  );
  assert.equal(
    response.status,
    expectedStatus,
    new URLSearchParams(params).toString(),
  );
  assert.match(response.headers.get('cache-control') ?? '', /no-store/);
  return response.json();
}

async function waitForGateway() {
  const url = searchUrl(gateway + '/api/providers/search', exactTokyo);
  const deadline = performance.now() + 30_000;
  let lastResult = 'no response';

  // Retry startup transients only on the known-good exact fixture search.
  while (performance.now() < deadline) {
    const remaining = Math.ceil(deadline - performance.now());
    const response = await fetch(url, {
      redirect: 'manual',
      signal: AbortSignal.timeout(Math.min(3000, Math.max(1, remaining))),
    }).catch((error) => {
      const code = error.cause?.code;
      if (
        error.name !== 'TimeoutError' &&
        !['ECONNREFUSED', 'ECONNRESET', 'UND_ERR_SOCKET'].includes(code)
      )
        throw error;
      lastResult = code ?? 'request timed out';
    });

    if (response?.status === 200) {
      assert.match(response.headers.get('cache-control') ?? '', /no-store/);
      const exact = await response.json();
      assert.equal(exact.items?.[0]?.providerName, exactTokyo.q);
      assert.equal(exact.matchMode, undefined);
      return;
    }
    if (response) {
      await response.body?.cancel();
      if (response.status !== 503)
        throw new Error(
          'Exact Tokyo gateway readiness expected HTTP 200, received HTTP ' +
            response.status +
            '.',
        );
      lastResult = 'HTTP 503';
    }
    await delay(Math.max(0, Math.min(500, deadline - performance.now())));
  }

  throw new Error(
    'Exact Tokyo search did not become ready through the loopback gateway within 30 seconds ' +
      '(last attempt: ' +
      lastResult +
      '). Check the local gateway and Discovery fixture.',
  );
}

function assertPage(page, ids, hasMore) {
  assert.equal(page.matchMode, mode);
  assert.deepEqual(
    page.items.map((item) => item.providerId),
    ids,
  );
  assert.equal(page.hasMore, hasMore);
  if (hasMore) assert.ok(page.nextCursor);
  else assert.equal(page.nextCursor, null);
}

function assertUnavailable(error) {
  assert.equal(error.code, 'SEARCH_UNAVAILABLE');
  assert.ok(error.traceId);
  assert.equal(error.items, undefined);
}

async function verifyGateway(disabled) {
  if (disabled) {
    assertUnavailable(await get(ranked, 503));
    return;
  }

  const query = { ...ranked, limit: '1' };
  const a = await get(query, 200);
  assertPage(a, [providers[0][0]], true);
  const b = await get({ ...query, cursor: a.nextCursor }, 200);
  assertPage(b, [providers[1][0]], true);
  assert.notEqual(a.nextCursor, b.nextCursor);
  assertPage(
    await get({ ...query, cursor: b.nextCursor }, 200),
    [providers[2][0]],
    false,
  );

  for (const selection of [filters, { ...filters, categories: 'HOMESTAY' }]) {
    const filtered = await get({ ...query, ...selection }, 200);
    assertPage(filtered, [providers[0][0]], false);
    const [room] = filtered.items;
    assert.deepEqual(room.offeredRoomTypes, ['SINGLE_TWIN_BED']);
    assert.deepEqual(room.amenities, ['FREE_WIFI']);
    assert.equal(room.stockBasis, 'STAY_AVAILABILITY');
    assert.equal(room.totalAvailableRooms, 2);
  }
  for (const changed of [
    { ...query, ...filters },
    { ...query, adults: '3' },
    { ...query, q: 'Homestay' },
    { ...query, limit: '2' },
    { ...tokyo, q: terms, limit: '1' },
  ]) {
    const error = await get({ ...changed, cursor: a.nextCursor }, 400);
    assert.equal(error.code, 'VALIDATION_FAILED');
    assert.ok(
      error.details.some(
        ({ field, issue }) =>
          field === 'cursor' && issue === 'ERR_INVALID_CURSOR',
      ),
    );
  }
  assertPage(await get(soldOut, 200), [], false);
  assertUnavailable(await get({ ...ranked, q: outage }, 503));
}

async function verifyBrowser(browser, width, disabled) {
  const options = {
    viewport: { width, height: 900 },
    reducedMotion: 'reduce',
    serviceWorkers: 'block',
  };
  const searches = [];
  const errors = [];
  async function openPage() {
    const context = await browser.newContext(options);
    await context.route('**/*', (route) => {
      const request = route.request();
      return new URL(request.url()).origin === origin &&
        request.method() === 'GET'
        ? route.continue()
        : route.abort();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(10000);
    page.on('pageerror', (error) => errors.push(error.message));
    await page.clock.setFixedTime(new Date('2027-01-10T12:00:00Z'));
    return page;
  }
  const page = await openPage();
  page.on('request', (request) => {
    const url = new URL(request.url());
    if (url.origin === origin && url.pathname === '/api/providers/search')
      searches.push(url.searchParams);
  });
  try {
    const modeToggle = page.getByRole('checkbox', {
      name: /Search beyond provider names/,
    });
    const apply = page.getByRole('button', { name: 'Apply filters' });
    const more = page.getByRole('button', { name: 'Load more' });
    const cards = page
      .getByRole('region', { name: 'Provider results' })
      .getByRole('heading', { level: 2 });
    const exact = page.getByRole('heading', {
      name: 'Tokyo Bay Hotel',
      exact: true,
    });
    const empty = page.getByText(
      'No rooms found. Try different dates or fewer filters.',
    );
    const retry = page.getByRole('button', { name: 'Retry search' });
    const waitFor = (index) =>
      page
        .getByRole('heading', { name: providers[index][1], exact: true })
        .waitFor();
    const openFilters = async () => {
      if (width === 390)
        await page.getByRole('button', { name: /^Filters/ }).click();
    };
    function assertSearch(params, hasCursor = false) {
      const pending = searches.splice(0);
      assert.equal(
        pending.length,
        1,
        'Expected one search request for this action',
      );
      const [actual] = pending;
      const cursor = actual.get('cursor');
      assert.deepEqual(
        Object.fromEntries(actual),
        hasCursor ? { ...params, cursor } : params,
      );
      if (hasCursor) assert.ok(cursor);
      return cursor;
    }

    if (disabled) {
      await page.goto(searchUrl(origin + '/search', ranked));
      await page.getByText(/This search link has invalid criteria/).waitFor();
      assert.equal(searches.length, 0);
    }
    await page.goto(searchUrl(origin + '/search', exactTokyo));
    await exact.waitFor();
    assertSearch(exactTokyo);
    await openFilters();
    if (disabled) {
      assert.equal(await modeToggle.count(), 0);
    } else {
      await page.getByRole('searchbox', { name: 'Search terms' }).fill(terms);
      await modeToggle.check();
      await apply.press('Enter');
      await waitFor(0);
      assertSearch(ranked);
      await more.press('Enter');
      await waitFor(1);
      await page.waitForFunction(
        (name) => document.activeElement?.textContent === name,
        providers[1][1],
      );
      const secondCursor = assertSearch(ranked, true);
      await more.press('Enter');
      await waitFor(2);
      assert.notEqual(assertSearch(ranked, true), secondCursor);
      assert.deepEqual(
        await cards.allTextContents(),
        providers.map(([, name]) => name),
      );
      assert.equal(await more.count(), 0);

      await openFilters();
      await page.getByRole('checkbox', { name: 'Single or twin bed' }).check();
      await page.getByRole('checkbox', { name: 'Wi-Fi', exact: true }).check();
      await apply.press('Enter');
      await waitFor(0);
      assertSearch({ ...ranked, ...filters });
      assert.deepEqual(await cards.allTextContents(), [providers[0][1]]);
      assert.equal(await more.count(), 0);
      const roomList = page.getByRole('link', {
        name: 'View rooms at ' + providers[0][1],
      });
      const listUrl = new URL(await roomList.getAttribute('href'), origin);
      assert.equal(
        listUrl.pathname,
        '/providers/' + providers[0][0] + '/rooms',
      );
      for (const [key, value] of Object.entries({
        ...stay,
        ...filters,
        matchMode: mode,
        q: terms,
      }))
        assert.equal(listUrl.searchParams.get(key), value, key);
      await roomList.press('Enter');
      const details = page.getByRole('link', {
        name: 'View details for Twin Room',
      });
      await details.waitFor();
      const detailUrl = new URL(await details.getAttribute('href'), origin);
      const roomId = '61d49a32-44b1-3dd0-97af-be1dcfc54533';
      assert.equal(detailUrl.pathname, listUrl.pathname + '/' + roomId);
      assert.ok(detailUrl.searchParams.get('branchId'));
      const detailPage = await openPage();
      try {
        await detailPage.goto(detailUrl.href);
        await detailPage
          .getByRole('heading', { name: 'Twin Room', exact: true })
          .waitFor();
        const checkout = detailPage.getByRole('link', {
          name: 'Continue to checkout',
        });
        const checkoutQuery = new URL(
          await checkout.getAttribute('href'),
          origin,
        ).searchParams;
        for (const [key, value] of Object.entries({
          ...stay,
          providerId: providers[0][0],
          roomId,
          branchId: detailUrl.searchParams.get('branchId'),
        }))
          assert.equal(checkoutQuery.get(key), value, key);
        const back = detailPage.getByRole('link', {
          name: 'Back to provider rooms',
        });
        assert.equal(
          new URL(await back.getAttribute('href'), origin).href,
          listUrl.href,
        );
      } finally {
        await detailPage.context().close();
      }

      await page.goto(searchUrl(origin + '/search', soldOut));
      await empty.waitFor();
      assertSearch(soldOut);
      assert.equal(await retry.count(), 0);
      await page.goto(searchUrl(origin + '/search', { ...ranked, q: outage }));
      await retry.waitFor();
      assertSearch({ ...ranked, q: outage });
      assert.equal(await empty.count(), 0);

      await page.goto(searchUrl(origin + '/search', ranked));
      await waitFor(0);
      assertSearch(ranked);
      await more.press('Enter');
      await waitFor(1);
      assertSearch(ranked, true);
      await openFilters();
      await modeToggle.uncheck();
      await apply.press('Enter');
      await empty.waitFor();
      assertSearch({ ...tokyo, q: terms });
    }
    assert.equal(
      await page.evaluate(
        () => document.documentElement.scrollWidth <= innerWidth,
      ),
      true,
    );
    assert.equal(searches.length, 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.context().close();
  }
}

async function main() {
  assert.ok(
    process.argv.length === 2 ||
      (process.argv.length === 3 && process.argv[2] === '--disabled'),
  );
  const disabled = process.argv[2] === '--disabled';
  await waitForGateway();
  console.log('Loopback gateway ready: exact Tokyo search returned HTTP 200.');
  await verifyGateway(disabled);
  console.log('Gateway/Discovery checks passed.');
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const width of [390, 1440]) {
      await verifyBrowser(browser, width, disabled);
      console.log(
        `Chromium ${width}px: ${disabled ? 'disabled mode and exact search' : 'ranked search and room handoff'} passed.`,
      );
    }
  } finally {
    await browser.close();
  }
}
main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
