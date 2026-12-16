import { afterEach, expect, test, vi } from 'vitest';
import { fetchProviderSearch, watchProviderSearch } from './providerSearch';

afterEach(() => vi.unstubAllGlobals());

const match = {
  providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
  providerName: 'Tokyo B Hotel',
  category: 'HOTEL',
  city: 'Tokyo',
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
    signal,
    headers: { Accept: 'application/json' },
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
    providerName: 'Da Nang Lotus Hotel',
    category: 'HOTEL',
    city: 'Da Nang',
    country: 'VN',
    cityCode: 'VN-DAD',
    offeredRoomTypes: ['DOUBLE_BED'],
    stockBasis: 'CATALOGUE',
    listedRoomCount: 4,
    startingPricePerNight: 50,
    sourceSquadId: 'SQUAD-9',
    branches: [
      {
        branchId: '5a785cec-ee98-448e-8867-7db1ac79906b',
        name: 'River House',
        address: '12 Bạch Đằng, Hải Châu, Đà Nẵng',
      },
    ],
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
  const query = 'city=Da+Nang&country=VN&cityCode=VN-DAD';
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
  stopOld();
  expect(request.mock.calls[0]?.[1].signal.aborted).toBe(true);
  const stopNew = watchProviderSearch(
    'amenities=FREE_WIFI&amenities=KITCHEN',
    received,
  );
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
