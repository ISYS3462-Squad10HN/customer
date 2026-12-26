// Verify the served browser UI against independent release evidence. See apps/web/CONTEXT.md.
const { chromium } = require('playwright');
const assert = require('node:assert/strict');

const timeout = 10000;
const utcDates = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium',
  timeZone: 'UTC',
});

async function guardRequests(context, base, blocked) {
  await context.route('**/*', async (route) => {
    const request = route.request();
    const target = new URL(request.url());
    const method = request.method();
    if (target.origin !== base.origin || target.protocol !== base.protocol) {
      blocked.add('cross-origin request');
      return route.abort();
    }
    if (method !== 'GET' && method !== 'HEAD') {
      blocked.add('disallowed request method (' + method + ')');
      return route.abort();
    }

    // Playwright's route handler can miss redirect hops. Fetch just the
    // approved request and never hand a redirect response to the browser.
    let response;
    try {
      response = await route.fetch({ maxRedirects: 0, timeout });
      if (
        response.status() >= 300 &&
        response.status() < 400 &&
        response.headers().location
      ) {
        blocked.add('redirect response');
        await route.abort();
      } else {
        await route.fulfill({ response });
      }
    } catch {
      if (!context.isClosed()) {
        blocked.add('same-origin read failed');
        await route.abort();
      }
    } finally {
      await response?.dispose();
    }
  });
  await context.routeWebSocket('**/*', (socket) => {
    blocked.add('WebSocket request');
    return socket.close({ code: 1008 });
  });
}

async function visibleText(locator, label) {
  const text = await locator.evaluate((element) => {
    const { width, height } = element.getBoundingClientRect();
    if (
      width > 0 &&
      height > 0 &&
      element.checkVisibility({
        opacityProperty: true,
        visibilityProperty: true,
      })
    ) {
      return element.innerText;
    }
    return null;
  });
  assert.notEqual(text, null, 'Expected visible ' + label);
  return text;
}

async function checkPage(page, releasesUrl, version, shortRevision, date) {
  page.setDefaultTimeout(timeout);
  const response = await page.goto(releasesUrl);
  assert.equal(response.status(), 200);
  assert.equal(page.url(), releasesUrl);
  await page
    .getByRole('heading', { level: 1, name: 'Release history' })
    .waitFor();

  const footer = page.locator('.portal-footer__version');
  assert.equal(
    await visibleText(footer.locator('span'), 'footer version'),
    'Web ' + version,
  );
  const link = footer.locator('a');
  assert.equal(
    await visibleText(link, 'release history link'),
    'Release history',
  );
  assert.equal(await link.getAttribute('href'), '/releases');
  assert.equal(
    await visibleText(page.locator('.web-build code'), 'short revision'),
    shortRevision,
  );

  const entries = page.locator('ol[aria-label="Web releases"] li');
  const versions = await entries.locator('strong').allTextContents();
  assert.ok(versions.length <= 10);
  assert.equal(new Set(versions).size, versions.length);
  assert.equal(versions[0], version);
  assert.equal(
    await visibleText(entries.first().locator('strong'), 'latest version'),
    version,
  );
  const latestDate = entries.first().locator('time');
  assert.equal(
    await latestDate.getAttribute('datetime'),
    date.toISOString().slice(0, 10),
  );
  assert.equal(
    await visibleText(latestDate, 'latest release date'),
    utcDates.format(date),
  );
  assert.ok(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  );
}

async function verify(origin, tag, revision, published) {
  const base = new URL(origin);
  assert.ok(
    (base.protocol === 'https:' ||
      (base.protocol === 'http:' &&
        ['localhost', '127.0.0.1', '[::1]'].includes(base.hostname))) &&
      base.href === base.origin + '/',
    'Expected an HTTPS or loopback origin without credentials, path or query',
  );
  assert.match(tag, /^web\/v(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)$/);
  assert.match(revision, /^[0-9a-f]{40}$/);
  assert.match(published, /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$/);
  const date = new Date(published);
  assert.equal(date.toISOString(), published.replace('Z', '.000Z'));
  const version = tag.slice(4);
  const shortRevision = revision.slice(0, 8);
  const browser = await chromium.launch({
    headless: true,
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE,
  });
  try {
    for (const width of [390, 1440]) {
      const context = await browser.newContext({
        viewport: { width, height: 900 },
        reducedMotion: 'reduce',
        locale: 'en-US',
        timezoneId: 'America/Los_Angeles',
        serviceWorkers: 'block',
      });
      const blocked = new Set();
      try {
        await guardRequests(context, base, blocked);
        const page = await context.newPage();
        await checkPage(
          page,
          base.origin + '/releases',
          version,
          shortRevision,
          date,
        );
      } finally {
        await context.close();
        if (blocked.size > 0) {
          console.error(
            'Browser request check failed: ' + [...blocked].join(', '),
          );
        }
      }
      assert.equal(
        blocked.size,
        0,
        'The page exceeded the read-only request boundary',
      );
      console.log(
        width,
        tag,
        shortRevision,
        published.slice(0, 10),
        'verified',
      );
    }
  } finally {
    await browser.close();
  }
}

verify(...process.argv.slice(2)).catch(() => {
  console.error(
    'Web release check failed. Check the origin, tag, source SHA, publication time and served page.',
  );
  process.exitCode = 1;
});
