import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { ProviderSearchFeedback } from './ProviderResults';
import { DiscoveryHome, DiscoverySearch, openHomeSearch } from './SearchPages';

const stay =
  'city=Tokyo&country=JP&cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15&adults=3&children=0&roomQuantity=2';

test('Home replaces the current stay before adding the Search history entry', () => {
  const navigate = vi.fn();
  openHomeSearch(`/search?${stay}`, navigate);
  expect(navigate.mock.calls).toEqual([
    [`/?${stay}`, true],
    [`/search?${stay}`],
  ]);
});

test('Home shows both optional stay dates in day/month/year order', () => {
  const markup = renderToStaticMarkup(
    <DiscoveryHome href="/" navigate={vi.fn()} />,
  );
  expect(markup.match(/dd\/mm\/yyyy/g)).toHaveLength(2);
});

test('Home renders the submitted values from its history entry', () => {
  const markup = renderToStaticMarkup(
    <DiscoveryHome href={`/?${stay}`} navigate={vi.fn()} />,
  );
  expect(markup.replace(/<[^>]+>/g, '')).toContain('Find your next stay.');
  expect(markup).toContain('Search stays');
  expect(markup).toContain('Explore destinations</h2>');
  expect(markup).toContain('name="cityCode" value="JP-TYO"');
  expect(markup).toContain('name="checkInDate" value="2027-01-12"');
  expect(markup).toContain('12/01/2027');
  expect(markup).toContain('15/01/2027');
  expect(markup).toContain('name="roomQuantity" value="2"');
});

test.each([
  ['[]', ['Tokyo Japan', 'Seoul South Korea']],
  [
    JSON.stringify([
      {
        cityCode: 'FR-LYS',
        countryCode: 'FR',
        name: 'Lyon',
        squadCode: 'SQUAD-4',
        timeZone: 'Europe/Paris',
      },
    ]),
    ['Tokyo Japan', 'Seoul South Korea', 'Lyon France'],
  ],
  [
    JSON.stringify([
      {
        cityCode: 'FR-PAR',
        countryCode: 'FR',
        name: 'Paris',
        squadCode: 'SQUAD-4',
        timeZone: 'Europe/Paris',
      },
      {
        cityCode: 'TH-BKK',
        countryCode: 'TH',
        name: 'Bangkok',
        squadCode: 'SQUAD-9',
        timeZone: 'Asia/Bangkok',
      },
      {
        cityCode: 'VN-HAN',
        countryCode: 'VN',
        name: 'Hanoi',
        squadCode: 'SQUAD-9',
        timeZone: 'Asia/Ho_Chi_Minh',
      },
      {
        cityCode: 'DE-BER',
        countryCode: 'DE',
        name: 'Berlin',
        squadCode: 'SQUAD-4',
        timeZone: 'Europe/Berlin',
      },
    ]),
    [
      'Tokyo Japan',
      'Seoul South Korea',
      'Hanoi Vietnam',
      'Bangkok Thailand',
      'Paris France',
      'Berlin Germany',
    ],
  ],
])(
  'Home shows one featured shortcut per enabled country',
  async (markets, expected) => {
    vi.stubEnv('VITE_PMS_MARKETS', markets);
    vi.resetModules();
    try {
      const { DiscoveryHome: Home } = await import('./SearchPages');
      const markup = renderToStaticMarkup(<Home href="/" navigate={vi.fn()} />);
      const text = markup.replace(/<[^>]+>/g, '');
      expect(text).toContain('Find your next stay.');
      expect(text).toContain(
        expected.length === 6
          ? 'Six countries to explore. Pick a city and choose your dates later.'
          : 'Browse stays now and choose your dates later.',
      );
      expect(
        Array.from(
          markup.matchAll(/aria-label="Browse stays in ([^"]+)"/g),
          (match) => match[1],
        ),
      ).toEqual(expected);
    } finally {
      vi.unstubAllEnvs();
      vi.resetModules();
    }
  },
);

test('Search restores valid details and offers recovery for a mismatched market', () => {
  const render = (href: string) =>
    renderToStaticMarkup(<DiscoverySearch href={href} navigate={vi.fn()} />);
  expect(render(`/search?${stay}`)).toContain('Searching for rooms');
  expect(render(`/search?${stay.replace('Tokyo', 'Kyoto')}`)).toContain(
    'This search link has invalid criteria.',
  );
  expect(render('/search')).not.toContain('role="alert"');
});

test('Search keeps invalid stay details editable and permits a 30-night stay', () => {
  const render = (query: string) =>
    renderToStaticMarkup(
      <DiscoverySearch href={'/search?' + query} navigate={vi.fn()} />,
    );
  const start = 'city=Tokyo&country=JP&cityCode=JP-TYO&checkInDate=2099-01-12';
  expect(render(start + '&checkOutDate=2099-02-11')).toContain(
    'Searching for rooms',
  );
  expect(render(start + '&checkOutDate=2099-02-12')).toContain(
    '30 nights or fewer',
  );
  expect(
    render(
      start + '&checkOutDate=2099-02-11&roomQuantity=3&adults=1&children=1',
    ),
  ).toContain('Choose at least one guest per room');
});

test('the result view keeps invalid, empty and unavailable outcomes distinct', () => {
  const retry = vi.fn();
  const actions = {
    retry,
    loadMore: vi.fn(),
    stay: {
      cityCode: 'JP-TYO',
      checkInDate: '2027-01-12',
      checkOutDate: '2027-01-15',
      roomQuantity: 2,
      adults: 3,
      children: 0,
    },
  };
  const completed = {
    kind: 'results',
    pages: 1,
    nextCursor: null,
    continuation: 'ready',
    focusAfterAppend: null,
  } as const;
  expect(
    renderToStaticMarkup(
      <ProviderSearchFeedback state={{ kind: 'invalid' }} {...actions} />,
    ),
  ).toContain('Check your search criteria');
  expect(
    renderToStaticMarkup(
      <ProviderSearchFeedback
        state={{ ...completed, providers: [] }}
        {...actions}
      />,
    ),
  ).toContain('No rooms found.');
  const outage = renderToStaticMarkup(
    <ProviderSearchFeedback state={{ kind: 'unavailable' }} {...actions} />,
  );
  expect(outage).toContain('Could not load rooms right now.');
  expect(outage).toContain('Retry search');
  const provider = {
    providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
    providerName: 'Tokyo B Hotel',
    category: 'HOTEL' as const,
    stockBasis: 'STAY_AVAILABILITY' as const,
    totalAvailableRooms: 4,
    startingPricePerNight: 58,
  };
  const match = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{ ...completed, providers: [provider] }}
      {...actions}
    />,
  );
  expect(match).toContain('Tokyo B Hotel');
  expect(match).toContain('4 rooms available');
  expect(match).toContain('58.00');
  expect(match).toContain('aria-label="View rooms at Tokyo B Hotel"');
  expect(match).toContain(
    'href="/providers/01a1f640-bc00-7cf6-bcad-121d5cd73070/rooms?cityCode=JP-TYO&amp;checkInDate=2027-01-12&amp;checkOutDate=2027-01-15&amp;roomQuantity=2&amp;adults=3&amp;children=0"',
  );
  expect(match).not.toContain('Load more');
  const catalogue = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{
        ...completed,
        providers: [
          {
            providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
            providerName: 'Hanoi Lotus Hotel',
            category: 'HOTEL',
            stockBasis: 'CATALOGUE',
            listedRoomCount: 4,
            startingPricePerNight: 50,
            sourceSquadId: 'SQUAD-9',
          },
        ],
      }}
      {...actions}
    />,
  );
  expect(catalogue).toContain('4 rooms listed.');
  expect(catalogue).toContain('Booking for shared listings is not available');
  expect(catalogue).not.toContain('4 rooms available');
  expect(catalogue).not.toContain('View rooms at Hanoi Lotus Hotel');
  const pending = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{ ...completed, providers: [provider], nextCursor: 'next' }}
      loadingMore
      {...actions}
    />,
  );
  expect(pending).toContain('aria-disabled="true"');
  // The message comes from a status that stays on the page, not a line above the button.
  expect(pending).toContain(
    '<span class="rs-visually-hidden" role="status">Loading more providers…</span>',
  );
  expect(pending).not.toContain('<p role="status">Loading more');
  expect(pending).toContain('class="rs-pending-label" data-pending="true"');
  // The longest label holds the width, so idle, pending and a retry share one size.
  expect(pending).toContain('class="rs-button rs-morph-hold"');
  expect(pending).toContain('data-morph-alt="Retry loading more"');
  // Idle, the same button keeps its size and its status is empty.
  const idle = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{ ...completed, providers: [provider], nextCursor: 'next' }}
      {...actions}
    />,
  );
  expect(idle).toContain('class="rs-pending-label"');
  expect(idle).not.toContain('data-pending');
  expect(idle).toContain('data-morph-alt="Retry loading more"');
  expect(idle).toContain(
    '<span class="rs-visually-hidden" role="status"></span>',
  );
  const expired = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{
        ...completed,
        providers: [provider],
        nextCursor: 'old',
        continuation: 'expired',
      }}
      {...actions}
    />,
  );
  expect(expired).toContain('Start search again');
  const failed = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{
        ...completed,
        providers: [provider],
        nextCursor: 'next',
        continuation: 'failed',
      }}
      {...actions}
    />,
  );
  expect(failed).toContain('Retry loading more');
  expect(failed).toContain('Tokyo B Hotel');
});

test('searching shows result-shaped skeleton cards with a shimmer', () => {
  const markup = renderToStaticMarkup(
    <DiscoverySearch href={`/search?${stay}`} navigate={vi.fn()} />,
  );
  expect(markup).toContain('Searching for rooms');
  // Each placeholder is a result card with invisible text, so the result's own type
  // and container queries place every bar.
  const count = (part: string) => markup.split(part).length - 1;
  expect(
    count('<p class="property-place"><span class="rs-skeleton__line">'),
  ).toBe(3);
  for (const part of [
    '<h2><span class="rs-skeleton__line">',
    'class="property-types"',
    'class="stay-amenities"',
    'class="discovery-provider__summary"',
    // A dated result adds a room count and has no date picker.
    'rooms available',
    'View rooms',
  ])
    expect(count(part)).toBe(3);
  expect(count('Choose dates')).toBe(0);
  // The status is outside the busy list, so it is read at once.
  expect(markup).toContain(
    '<p role="status" tabindex="-1">Searching for rooms…</p>' +
      '<ul class="discovery-provider-list" aria-busy="true" aria-hidden="true">',
  );
  // Without dates, each result also offers its date picker.
  const undated = renderToStaticMarkup(
    <DiscoverySearch
      href="/search?city=Tokyo&country=JP&cityCode=JP-TYO"
      navigate={vi.fn()}
    />,
  );
  expect(undated.split('Choose dates').length - 1).toBe(3);
  expect(undated).not.toContain('rooms available');
});

test('no results explains why and offers a fresh search as the one next step', () => {
  const markup = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{
        kind: 'results',
        pages: 1,
        nextCursor: null,
        continuation: 'ready',
        focusAfterAppend: null,
        providers: [],
      }}
      retry={vi.fn()}
      loadMore={vi.fn()}
      stay={{
        cityCode: 'JP-TYO',
        checkInDate: '2027-01-12',
        checkOutDate: '2027-01-15',
        roomQuantity: 2,
        adults: 3,
        children: 0,
      }}
    />,
  );
  expect(markup).toContain('rs-state--empty');
  expect(markup).toContain('No rooms found.');
  expect(markup).toMatch(/href="\/search"[^>]*>Start a new search/);
});
