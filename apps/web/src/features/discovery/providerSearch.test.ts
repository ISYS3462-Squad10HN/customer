import { afterEach, expect, test, vi } from 'vitest';
import { fetchProviderSearch, watchProviderSearch } from './providerSearch';

import { parseRoomListHref, providerRoomsHref } from './roomList';
import { parseSearchCriteria } from './searchCriteria';

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

const match = {
  providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
  providerName: 'Tokyo B Hotel',
  category: 'HOTEL',
  city: 'Tokyo',
  country: 'JP',
  cityCode: 'JP-TYO',
  amenities: ['FREE_WIFI', 'KITCHEN'],
  offeredRoomTypes: ['DOUBLE_BED'],
  stockBasis: 'STAY_AVAILABILITY',
  totalAvailableRooms: 4,
  startingPricePerNight: 58,
};

test('uses the pinned HTTP path and keeps repeated filters and the cancellation signal', async () => {
  const signal = new AbortController().signal;
  const request = vi
    .fn()
    .mockResolvedValue(
      Response.json({ items: [match], nextCursor: null, hasMore: false }),
    );
  vi.stubGlobal('fetch', request);
  const query = 'city=Tokyo&amenities=FREE_WIFI&amenities=KITCHEN';
  expect(await fetchProviderSearch(query, signal)).toEqual({
    kind: 'results',
    providers: [match],
    nextCursor: null,
  });
  expect(request).toHaveBeenCalledWith(`/api/providers/search?${query}`, {
    redirect: 'error',
    signal,
    headers: { Accept: 'application/json' },
  });
});

test.each([
  ['JP-TYO', 'Tokyo', null],
  ['KR-SEL', 'Seoul', null],
  ['VN-HAN', 'Hanoi', 'SQUAD-9'],
  ['FR-PAR', 'Paris', 'SQUAD-4'],
])('requires an exact USD cent price for %s', async (cityCode, city, owner) => {
  const { totalAvailableRooms, ...base } = match;
  const provider = {
    ...base,
    city,
    country: cityCode.slice(0, 2),
    cityCode,
    ...(owner
      ? {
          stockBasis: 'CATALOGUE',
          listedRoomCount: totalAvailableRooms,
          sourceSquadId: owner,
        }
      : { stockBasis: 'STAY_AVAILABILITY', totalAvailableRooms }),
  };
  const price = (startingPricePerNight: number) => ({
    ...provider,
    startingPricePerNight,
  });
  const page = (startingPricePerNight: number) =>
    Response.json({
      items: [price(startingPricePerNight)],
      nextCursor: null,
      hasMore: false,
    });
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValueOnce(page(58.25))
      .mockResolvedValueOnce(page(0))
      .mockResolvedValueOnce(page(58.251)),
  );
  const signal = new AbortController().signal;
  expect(await fetchProviderSearch('', signal)).toEqual({
    kind: 'results',
    providers: [price(58.25)],
    nextCursor: null,
  });
  expect(await fetchProviderSearch('', signal)).toEqual({
    kind: 'results',
    providers: [price(0)],
    nextCursor: null,
  });
  // Do not silently round a source value that violates the UsdAmount contract.
  expect(await fetchProviderSearch('', signal)).toEqual({
    kind: 'unavailable',
  });
});

test.each([
  [
    200,
    {
      items: [{ ...match, amenities: ['UNKNOWN'] }],
      nextCursor: null,
      hasMore: false,
    },
    { kind: 'unavailable' },
  ],
  [
    200,
    { items: [], nextCursor: null, hasMore: false },
    { kind: 'results', providers: [], nextCursor: null },
  ],
  [400, { code: 'VALIDATION_FAILED' }, { kind: 'invalid' }],
  [503, { code: 'SEARCH_UNAVAILABLE' }, { kind: 'unavailable' }],
  [
    200,
    {
      items: [{ ...match, stockBasis: 'CATALOGUE' }],
      nextCursor: null,
      hasMore: false,
    },
    { kind: 'unavailable' },
  ],
  [
    200,
    {
      items: [{ ...match, totalAvailableRooms: -1 }],
      nextCursor: null,
      hasMore: false,
    },
    { kind: 'unavailable' },
  ],
  [
    200,
    { items: [], hasMore: true, nextCursor: null },
    { kind: 'unavailable' },
  ],
  [200, { items: [] }, { kind: 'unavailable' }],
])(
  'decodes response status %i without presenting an invalid reply as empty',
  async (status, body, outcome) => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(Response.json(body, { status })),
    );
    expect(await fetchProviderSearch('', new AbortController().signal)).toEqual(
      outcome,
    );
  },
);

test('accepts catalogue counts without treating them as stay availability', async () => {
  const catalogue = {
    providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
    providerName: 'Hanoi Lotus Hotel',
    category: 'HOTEL',
    city: 'Hanoi',
    country: 'VN',
    cityCode: 'VN-HAN',
    offeredRoomTypes: ['DOUBLE_BED'],
    stockBasis: 'CATALOGUE',
    listedRoomCount: 4,
    startingPricePerNight: 50,
    sourceSquadId: 'SQUAD-9',
  };
  const page = { nextCursor: null, hasMore: false };
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValueOnce(Response.json({ ...page, items: [catalogue] }))
      .mockResolvedValueOnce(
        Response.json({
          ...page,
          items: [{ ...catalogue, totalAvailableRooms: 4 }],
        }),
      )
      .mockResolvedValueOnce(
        Response.json({ ...page, items: [{ ...match, listedRoomCount: 4 }] }),
      ),
  );
  const signal = new AbortController().signal;
  const query = 'city=Hanoi&country=VN&cityCode=VN-HAN';
  expect(await fetchProviderSearch(query, signal)).toEqual({
    kind: 'results',
    providers: [catalogue],
    nextCursor: null,
  });
  expect(await fetchProviderSearch(query, signal)).toEqual({
    kind: 'unavailable',
  });
  expect(await fetchProviderSearch('', signal)).toEqual({
    kind: 'unavailable',
  });
});

test.each([
  ['JP', 'SQUAD-9', 'unavailable'],
  ['KR', null, 'results'],
  ['VN', null, 'unavailable'],
  ['TH', 'SQUAD-4', 'unavailable'],
  ['FR', 'SQUAD-4', 'results'],
  ['DE', 'SQUAD-10', 'unavailable'],
  ['US', 'SQUAD-4', 'unavailable'],
])(
  'checks the listing owner for %s and %s',
  async (country, sourceSquadId, expected) => {
    const { totalAvailableRooms, ...base } = match;
    const item = {
      ...base,
      country,
      cityCode: country + '-ABC',
      sourceSquadId,
      stockBasis: 'CATALOGUE',
      listedRoomCount: totalAvailableRooms,
    };
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValue(
          Response.json({ items: [item], hasMore: false, nextCursor: null }),
        ),
    );
    expect(
      (await fetchProviderSearch('', new AbortController().signal)).kind,
    ).toBe(expected);
  },
);

test('reports a failed connection as unavailable', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockRejectedValue(new TypeError('Network error')),
  );
  expect(await fetchProviderSearch('', new AbortController().signal)).toEqual({
    kind: 'unavailable',
  });
});

test('a filter change cancels the old continuation and starts a fresh first page', async () => {
  let resolveOld!: (response: Response) => void;
  const old = new Promise<Response>((resolve) => {
    resolveOld = resolve;
  });
  const newPage = Response.json({
    items: [match],
    nextCursor: 'fixtures-next',
    hasMore: true,
  });
  const request = vi
    .fn()
    .mockReturnValueOnce(old)
    .mockResolvedValueOnce(newPage);
  const received = vi.fn();
  vi.stubGlobal('fetch', request);
  const stopOld = watchProviderSearch('q=old', received, 'cursor+a/=');
  await Promise.resolve();
  stopOld();
  expect(request.mock.calls[0]?.[1].signal.aborted).toBe(true);
  const stopNew = watchProviderSearch(
    'amenities=FREE_WIFI&amenities=KITCHEN',
    received,
  );
  await Promise.resolve();
  expect(request.mock.calls[0]?.[0]).toBe(
    '/api/providers/search?q=old&cursor=cursor%2Ba%2F%3D',
  );
  expect(request.mock.calls[1]?.[0]).toBe(
    '/api/providers/search?amenities=FREE_WIFI&amenities=KITCHEN',
  );
  await vi.waitFor(() =>
    expect(received).toHaveBeenCalledExactlyOnceWith({
      kind: 'results',
      providers: [match],
      nextCursor: 'fixtures-next',
    }),
  );
  const oldResponse = Response.json({
    items: [],
    nextCursor: null,
    hasMore: false,
  });
  const decodeOld = vi.spyOn(oldResponse, 'json');
  resolveOld(oldResponse);
  await vi.waitFor(() => expect(decodeOld).toHaveBeenCalledOnce());
  expect(received).toHaveBeenCalledOnce();
  stopNew();
});

test('a stalled request expires once and cannot replace a recovered search', async () => {
  vi.useFakeTimers();
  try {
    let reply!: (r: Response) => void;
    const request = vi.fn(
      () =>
        new Promise<Response>((resolve) => {
          reply = resolve;
        }),
    );
    vi.stubGlobal('fetch', request);
    const received = vi.fn();
    const stop = watchProviderSearch('city=Tokyo', received);
    await vi.advanceTimersByTimeAsync(10000);
    expect(received).toHaveBeenCalledExactlyOnceWith({
      kind: 'unavailable',
      timedOut: true,
    });
    reply(Response.json({ items: [], nextCursor: null, hasMore: false }));
    await vi.advanceTimersByTimeAsync(1);
    expect(received).toHaveBeenCalledOnce();
    stop();
  } finally {
    vi.useRealTimers();
  }
});

test('accepts the gateway deadline error with its trace before the browser aborts, then retries', async () => {
  vi.useFakeTimers();
  try {
    const request = vi
      .fn()
      .mockImplementationOnce(
        () =>
          new Promise<Response>((resolve) => {
            setTimeout(
              () =>
                resolve(
                  Response.json(
                    {
                      code: 'SEARCH_UNAVAILABLE',
                      traceId: 'search-deadline-1',
                    },
                    { status: 503 },
                  ),
                ),
              5000,
            );
          }),
      )
      .mockResolvedValueOnce(
        Response.json({ items: [], nextCursor: null, hasMore: false }),
      );
    vi.stubGlobal('fetch', request);
    const received = vi.fn();
    const stop = watchProviderSearch('city=Tokyo', received);
    await vi.advanceTimersByTimeAsync(5000);
    expect(received).toHaveBeenCalledExactlyOnceWith({
      kind: 'unavailable',
      traceId: 'search-deadline-1',
    });
    stop();
    const stopRetry = watchProviderSearch('city=Tokyo', received);
    await vi.advanceTimersByTimeAsync(5000);
    expect(received).toHaveBeenCalledTimes(2);
    expect(received).toHaveBeenLastCalledWith({
      kind: 'results',
      providers: [],
      nextCursor: null,
    });
    stopRetry();
  } finally {
    vi.useRealTimers();
  }
});

test.each(['bad id', '', null])(
  'rejects a non-navigable provider ID %s',
  async (providerId) => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        Response.json({
          items: [{ ...match, providerId }],
          hasMore: false,
          nextCursor: null,
        }),
      ),
    );
    expect(await fetchProviderSearch('', new AbortController().signal)).toEqual(
      { kind: 'unavailable' },
    );
  },
);

test('an immediately discarded effect never sends its request', async () => {
  const request = vi.fn();
  vi.stubGlobal('fetch', request);
  watchProviderSearch('city=Tokyo', vi.fn())();
  await Promise.resolve();
  expect(request).not.toHaveBeenCalled();
});

test.each([
  { city: 'Seoul', country: 'KR', cityCode: 'KR-SEL' },
  { city: 'Kyoto' },
  { cityCode: 'JP-OSA' },
  { city: undefined },
  { country: undefined },
  { cityCode: undefined },
  { offeredRoomTypes: undefined },
  { offeredRoomTypes: ['INVALID'] },
])(
  'rejects a whole page containing an invalid market or missing room types %o',
  async (bad) => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        Response.json({
          items: [
            match,
            {
              ...match,
              providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73071',
              ...bad,
            },
          ],
          nextCursor: null,
          hasMore: false,
        }),
      ),
    );
    expect(
      await fetchProviderSearch(
        'city=Tokyo&country=JP&cityCode=JP-TYO',
        new AbortController().signal,
      ),
    ).toEqual({ kind: 'unavailable' });
  },
);

test.each(['OTHER', undefined])(
  'a 400 with code %s cannot reset paging from cursor details alone',
  async (code) => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        Response.json(
          {
            code,
            details: [{ field: 'cursor', issue: 'ERR_INVALID_CURSOR' }],
          },
          { status: 400 },
        ),
      ),
    );
    expect(
      await fetchProviderSearch(
        'city=Tokyo',
        new AbortController().signal,
        'next',
      ),
    ).toEqual({ kind: 'invalid' });
  },
);

test('preserves full-text ranking and cursor, refusing an old reply without an exact retry', async () => {
  const other = {
    ...match,
    providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73071',
  };
  const ranked = { items: [other, match], hasMore: true, nextCursor: 'rank-2' };
  const request = vi
    .fn()
    .mockResolvedValueOnce(
      Response.json({ ...ranked, matchMode: 'FULL_TEXT_V1' }),
    )
    .mockResolvedValueOnce(Response.json(ranked));
  vi.stubGlobal('fetch', request);
  const query =
    'city=Tokyo&country=JP&cityCode=JP-TYO&matchMode=FULL_TEXT_V1&q=Single+Bed&amenities=FREE_WIFI';
  const signal = new AbortController().signal;
  expect(await fetchProviderSearch(query, signal)).toMatchObject({
    kind: 'results',
    providers: [other, match],
    nextCursor: 'rank-2',
  });
  expect(await fetchProviderSearch(query, signal, 'rank-2')).toMatchObject({
    kind: 'unavailable',
  });
  expect(request.mock.calls[1]![0]).toContain(query + '&cursor=rank-2');
  expect(request).toHaveBeenCalledTimes(2);
});

test('room links retain the ranked query and disabled builds reject the mode', () => {
  const stay = {
    cityCode: 'JP-TYO',
    q: 'Single Bed',
    matchMode: 'FULL_TEXT_V1' as const,
  };
  const href = providerRoomsHref(match.providerId, stay)!;
  expect(href).toContain('matchMode=FULL_TEXT_V1');
  vi.stubEnv('VITE_PP_FULL_TEXT', 'true');
  expect(parseRoomListHref(href)?.criteria).toMatchObject(stay);
  const params = new URLSearchParams(
    'city=Tokyo&country=JP&cityCode=JP-TYO&matchMode=ANY',
  );
  expect(parseSearchCriteria(params)).toEqual({
    kind: 'invalid',
    field: 'matchMode',
  });
  vi.stubEnv('VITE_PP_FULL_TEXT', 'false');
  params.set('matchMode', 'FULL_TEXT_V1');
  expect(parseSearchCriteria(params)).toEqual({
    kind: 'invalid',
    field: 'matchMode',
  });
});
