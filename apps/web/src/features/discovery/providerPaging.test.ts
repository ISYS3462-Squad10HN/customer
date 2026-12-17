// @vitest-environment jsdom
import { act, createElement, useEffect } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { useProviderPaging } from './providerPaging';

const load = vi.fn<typeof fetch>();
const testId = (name: string) =>
  `00000000-0000-4000-8000-${name.charCodeAt(0).toString(16).padStart(12, '0')}`;
const page = (
  ids: string[],
  nextCursor: string | null,
  city = 'Tokyo',
  country = 'JP',
  cityCode = 'JP-TYO',
) =>
  Response.json({
    items: ids.map((providerName) => ({
      providerId: testId(providerName),
      providerName,
      category: 'HOTEL',
      city,
      country,
      cityCode,
      offeredRoomTypes: ['DOUBLE_BED'],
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
    providers: [
      { providerId: testId('A') },
      { providerId: testId('B') },
      { providerId: testId('C') },
    ],
    focusAfterAppend: testId('C'),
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
    .mockResolvedValueOnce(page(['Seoul'], null, 'Seoul', 'KR', 'KR-SEL'));
  await render();
  await act(() => current.loadMore());
  expect(current.loadingMore).toBe(true);
  expect(load.mock.calls[1]?.[0]).toContain('cursor=a%2B%2F%3D');
  await render('city=Seoul');
  expect(load.mock.calls[1]?.[1]?.signal?.aborted).toBe(true);
  expect(load.mock.calls[2]?.[0]).toBe('/api/providers/search?city=Seoul');
  await act(() => resolveOld(page(['Old'], null)));
  expect(current.view).toMatchObject({
    providers: [{ providerId: testId('Seoul') }],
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
    providers: [{ providerId: testId('A') }],
    pages: 1,
    continuation: 'failed',
    nextCursor: 'next',
  });
  await act(() => current.loadMore());
  expect(load.mock.calls[2]?.[0]).toBe(load.mock.calls[1]?.[0]);
  expect(current.view).toMatchObject({
    continuation: 'ready',
    pages: 2,
    focusAfterAppend: testId('B'),
  });
});

test('counts completed pages for Back navigation and resets depth for a new market', async () => {
  load
    .mockResolvedValueOnce(page(['A'], 'two'))
    .mockResolvedValueOnce(page(['A', 'B'], 'three'))
    .mockResolvedValueOnce(page(['C'], null))
    .mockResolvedValueOnce(page(['D'], null, 'Seoul', 'KR', 'KR-SEL'));
  await render();
  expect(current.view).toMatchObject({ pages: 1 });
  await act(() => current.loadMore());
  expect(current.view).toMatchObject({ pages: 2 });
  await act(() => current.loadMore());
  expect(current.view).toMatchObject({ pages: 3, nextCursor: null });
  await render('city=Seoul');
  expect(current.view).toMatchObject({
    pages: 1,
    providers: [{ providerId: testId('D') }],
  });
});

test.each(['typed cursor error', 'repeated cursor', 'no progress'])(
  'restarts after a %s continuation',
  async (reason) => {
    const failed =
      reason === 'typed cursor error'
        ? Response.json(
            {
              code: 'VALIDATION_FAILED',
              traceId: 'trace-1',
              details: [{ field: 'cursor', issue: 'ERR_INVALID_CURSOR' }],
            },
            { status: 400 },
          )
        : reason === 'repeated cursor'
          ? page(['B'], 'next')
          : page(['A'], 'different');
    load
      .mockResolvedValueOnce(page(['A'], 'next'))
      .mockResolvedValueOnce(failed)
      .mockResolvedValueOnce(page([], null));
    await render();
    await act(() => current.loadMore());
    expect(current.view).toMatchObject({
      providers: [{ providerId: testId('A') }],
      continuation: 'expired',
    });
    await act(() => current.loadMore());
    expect(load).toHaveBeenCalledTimes(2);
    await act(() => current.retry());
    expect(load.mock.calls[2]?.[0]).toBe(load.mock.calls[0]?.[0]);
    expect(current.view).toMatchObject({ kind: 'results', providers: [] });
  },
);

test.each([
  [{ field: 'cityCode', issue: 'ERR_INVALID_LOCATION' }],
  [{ field: 'adults', issue: 'INVALID_VALUE' }],
])(
  'does not treat non-cursor validation errors as expired cursors',
  async (detail) => {
    load
      .mockResolvedValueOnce(page(['A'], 'next'))
      .mockResolvedValueOnce(
        Response.json(
          { code: 'VALIDATION_FAILED', traceId: 'trace-1', details: [detail] },
          { status: 400 },
        ),
      );
    await render();
    await act(() => current.loadMore());
    expect(current.view).toMatchObject({
      providers: [{ providerId: testId('A') }],
      continuation: 'rejected',
    });
    expect(current.loadMore).not.toBeUndefined();
    expect(current.view).not.toMatchObject({ continuation: 'expired' });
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
