// @vitest-environment jsdom
import { act, createElement, useEffect } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { useProviderPaging } from './providerPaging';

const id = (letter: string) => '01a1f640-bc00-7cf6-bcad-121d5cd7307' + letter;
const load = vi.fn<typeof fetch>();
const page = (ids: string[], nextCursor: string | null) =>
  Response.json({
    items: ids.map((providerId) => ({
      providerId: id(providerId),
      providerName: providerId,
      city: 'Tokyo',
      country: 'JP',
      cityCode: 'JP-TYO',
      offeredRoomTypes: ['DOUBLE_BED'],
      category: 'HOTEL',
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
    .mockResolvedValueOnce(page(['b', 'C', 'C'], null));
  await render();
  await act(() => {
    current.loadMore();
    current.loadMore();
  });
  expect(current.view).toMatchObject({
    kind: 'results',
    providers: [
      { providerId: id('A') },
      { providerId: id('B') },
      { providerId: id('C') },
    ],
    focusAfterAppend: id('C'),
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
    .mockResolvedValueOnce(page(['A'], 'a+/='))
    .mockReturnValueOnce(pending)
    .mockResolvedValueOnce(page(['B'], null));
  await render();
  await act(() => current.loadMore());
  expect(current.loadingMore).toBe(true);
  expect(load.mock.calls[1]?.[0]).toContain('cursor=a%2B%2F%3D');
  await render('city=Tokyo&country=JP');
  expect(load.mock.calls[1]?.[1]?.signal?.aborted).toBe(true);
  expect(load.mock.calls[2]?.[0]).toBe(
    '/api/providers/search?city=Tokyo&country=JP',
  );
  await act(() => resolveOld(page(['C'], null)));
  expect(current.view).toMatchObject({
    providers: [{ providerId: id('B') }],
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
    providers: [{ providerId: id('A') }],
    pages: 1,
    continuation: 'failed',
    nextCursor: 'next',
  });
  await act(() => current.loadMore());
  expect(load.mock.calls[2]?.[0]).toBe(load.mock.calls[1]?.[0]);
  expect(current.view).toMatchObject({
    continuation: 'ready',
    pages: 2,
    focusAfterAppend: id('B'),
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
  await render('city=Tokyo&country=JP');
  expect(current.view).toMatchObject({
    pages: 1,
    providers: [{ providerId: id('D') }],
  });
});

test.each(['rejected', 'repeated', 'no progress'])(
  'handles a %s continuation without automatic requests',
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
      providers: [{ providerId: id('A') }],
      continuation: reason === 'rejected' ? 'expired' : 'failed',
    });
    expect(load).toHaveBeenCalledTimes(2);
    if (reason === 'rejected') {
      await act(() => current.loadMore());
      expect(load).toHaveBeenCalledTimes(2);
      await act(() => current.retry());
      expect(load.mock.calls[2]?.[0]).toBe(load.mock.calls[0]?.[0]);
      expect(current.view).toMatchObject({ kind: 'results', providers: [] });
    } else {
      await act(() => current.loadMore());
      expect(load.mock.calls[2]?.[0]).toBe(load.mock.calls[1]?.[0]);
      expect(current.view).toMatchObject({
        kind: 'results',
        providers: [{ providerId: id('A') }],
        nextCursor: null,
      });
    }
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
