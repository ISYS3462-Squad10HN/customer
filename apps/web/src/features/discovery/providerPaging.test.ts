// @vitest-environment jsdom
import { act, createElement, useEffect } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { useProviderPaging } from './providerPaging';

const load = vi.fn<typeof fetch>();
const page = (ids: string[], nextCursor: string | null) =>
  Response.json({
    items: ids.map((providerId) => ({
      providerId,
      providerName: providerId,
      category: 'HOTEL',
      city: ['Seoul', 'D'].includes(providerId) ? 'Seoul' : 'Tokyo',
      country: ['Seoul', 'D'].includes(providerId) ? 'KR' : 'JP',
      cityCode: ['Seoul', 'D'].includes(providerId) ? 'KR-SEL' : 'JP-TYO',
      offeredRoomTypes: [],
      stockBasis: 'STAY_AVAILABILITY',
      totalAvailableRooms: 2,
      startingPricePerNight: 58,
    })),
    nextCursor,
    hasMore: nextCursor !== null,
  });
let root: ReturnType<typeof createRoot>;
let current: ReturnType<typeof useProviderPaging>;
function Consumer({ query }: { query: string }) {
  const result = useProviderPaging(query);
  useEffect(() => {
    current = result;
  }, [result]);
  return null;
}
async function render(query = 'city=Tokyo') {
  await act(() => root.render(createElement(Consumer, { query })));
}
beforeEach(() => {
  root = createRoot(document.createElement('div'));
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', load.mockReset());
});
afterEach(() => {
  act(() => root.unmount());
  vi.unstubAllGlobals();
});

test('appends once in order, deduplicates, and stops at the last cursor', async () => {
  load
    .mockResolvedValueOnce(page(['A', 'B'], 'two'))
    .mockResolvedValueOnce(page(['B', 'C', 'C'], null));
  await render();
  await act(() => {
    current.loadMore();
    current.loadMore();
  });
  expect(current.view).toMatchObject({
    kind: 'results',
    providers: [{ providerId: 'A' }, { providerId: 'B' }, { providerId: 'C' }],
    focusAfterAppend: 'C',
    nextCursor: null,
  });
  await act(() => current.loadMore());
  expect(load).toHaveBeenCalledTimes(2);
});

test('changing the market cancels an old continuation and ignores a late reply', async () => {
  let resolveOld!: (value: Response) => void;
  const pending = new Promise<Response>((resolve) => {
    resolveOld = resolve;
  });
  load
    .mockResolvedValueOnce(page(['Tokyo'], 'a+/='))
    .mockReturnValueOnce(pending)
    .mockResolvedValueOnce(page(['Seoul'], null));
  await render();
  await act(() => current.loadMore());
  expect(current.loadingMore).toBe(true);
  expect(load.mock.calls[1]?.[0]).toContain('cursor=a%2B%2F%3D');
  await render('city=Seoul');
  expect(load.mock.calls[1]?.[1]?.signal?.aborted).toBe(true);
  expect(load.mock.calls[2]?.[0]).toBe('/api/providers/search?city=Seoul');
  await act(() => resolveOld(page(['Old'], null)));
  expect(current.view).toMatchObject({
    providers: [{ providerId: 'Seoul' }],
    nextCursor: null,
  });
});

test('preserves the visible results and retries the exact unavailable page', async () => {
  load
    .mockResolvedValueOnce(page(['A'], 'next'))
    .mockResolvedValueOnce(new Response(null, { status: 503 }))
    .mockResolvedValueOnce(page(['B'], null));
  await render();
  await act(() => current.loadMore());
  expect(current.view).toMatchObject({
    providers: [{ providerId: 'A' }],
    pages: 1,
    continuation: 'failed',
    nextCursor: 'next',
  });
  await act(() => current.loadMore());
  expect(load.mock.calls[2]?.[0]).toBe(load.mock.calls[1]?.[0]);
  expect(current.view).toMatchObject({
    continuation: 'ready',
    pages: 2,
    focusAfterAppend: 'B',
  });
});

test('counts completed pages for Back navigation and resets depth for a new market', async () => {
  load
    .mockResolvedValueOnce(page(['A'], 'two'))
    .mockResolvedValueOnce(page(['A', 'B'], 'three'))
    .mockResolvedValueOnce(page(['C'], null))
    .mockResolvedValueOnce(page(['D'], null));
  await render();
  expect(current.view).toMatchObject({ pages: 1 });
  await act(() => current.loadMore());
  expect(current.view).toMatchObject({ pages: 2 });
  await act(() => current.loadMore());
  expect(current.view).toMatchObject({ pages: 3, nextCursor: null });
  await render('city=Seoul');
  expect(current.view).toMatchObject({
    pages: 1,
    providers: [{ providerId: 'D' }],
  });
});

test.each(['rejected', 'repeated', 'no progress'])(
  'restarts after a %s continuation',
  async (reason) => {
    const failed =
      reason === 'rejected'
        ? Response.json(
            {
              code: 'VALIDATION_FAILED',
              details: [{ field: 'cursor', issue: 'ERR_INVALID_CURSOR' }],
            },
            { status: 400 },
          )
        : reason === 'repeated'
          ? page(['B'], 'next')
          : page(['A'], 'different');
    load
      .mockResolvedValueOnce(page(['A'], 'next'))
      .mockResolvedValueOnce(failed)
      .mockResolvedValueOnce(page([], null));
    await render();
    await act(() => current.loadMore());
    expect(current.view).toMatchObject({
      providers: [{ providerId: 'A' }],
      continuation: 'expired',
    });
    await act(() => current.loadMore());
    expect(load).toHaveBeenCalledTimes(2);
    await act(() => current.retry());
    expect(load.mock.calls[2]?.[0]).toBe(load.mock.calls[0]?.[0]);
    expect(current.view).toMatchObject({ kind: 'results', providers: [] });
  },
);

test('distinguishes a first-page outage from an empty search', async () => {
  load
    .mockRejectedValueOnce(new Error('offline'))
    .mockResolvedValueOnce(page([], null));
  await render();
  expect(current.view).toEqual({ kind: 'unavailable' });
  await act(() => current.retry());
  expect(current.view).toMatchObject({ kind: 'results', providers: [] });
});

test.each([
  {
    code: 'VALIDATION_FAILED',
    details: [{ field: 'cityCode', issue: 'ERR_INVALID_LOCATION' }],
  },
  { code: 'VALIDATION_FAILED' },
  {
    code: 'VALIDATION_FAILED',
    details: [
      { field: 'cursor', issue: 'ERR_INVALID_CURSOR' },
      { field: 'q', issue: 'UNKNOWN' },
    ],
  },
])(
  'does not treat other validation failures as an expired cursor: %j',
  async (body) => {
    load
      .mockResolvedValueOnce(page(['A'], 'next'))
      .mockResolvedValueOnce(Response.json(body, { status: 400 }));
    await render();
    await act(() => current.loadMore());
    expect(current.view).toMatchObject({ kind: 'invalid' });
    expect(current.view).not.toHaveProperty('continuation');
    await act(() => current.loadMore());
    expect(load).toHaveBeenCalledTimes(2);
  },
);
