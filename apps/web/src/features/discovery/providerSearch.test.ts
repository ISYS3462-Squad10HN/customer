import { afterEach, expect, test, vi } from 'vitest';
import { fetchProviderSearch, watchProviderSearch } from './providerSearch';

afterEach(() => vi.unstubAllGlobals());

const match = {
  providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
  providerName: 'Tokyo B Hotel',
  category: 'HOTEL',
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
  });
  expect(request).toHaveBeenCalledWith(`/api/providers/search?${query}`, {
    signal,
    headers: { Accept: 'application/json' },
  });
});

test.each([
  [
    200,
    { items: [], nextCursor: null, hasMore: false },
    { kind: 'results', providers: [] },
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

test('reports a failed connection as unavailable', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockRejectedValue(new TypeError('Network error')),
  );
  expect(await fetchProviderSearch('', new AbortController().signal)).toEqual({
    kind: 'unavailable',
  });
});

test('cancels the old query and ignores its reply after the new query finishes', async () => {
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
  const stopOld = watchProviderSearch('q=old', received);
  stopOld();
  expect(request.mock.calls[0]?.[1].signal.aborted).toBe(true);
  const stopNew = watchProviderSearch('q=new', received);
  await vi.waitFor(() =>
    expect(received).toHaveBeenCalledExactlyOnceWith({
      kind: 'results',
      providers: [match],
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
