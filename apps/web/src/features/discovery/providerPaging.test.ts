import { expect, test } from 'vitest';
import { providerPaging, startProviderPaging } from './providerPaging';
import type { ProviderPaging } from './providerPaging';
import type { ProviderResult, ProviderSearchOutcome } from './providerSearch';

const result = (id: string): ProviderResult => ({
  providerId: id,
  providerName: id,
  category: 'HOTEL',
  totalAvailableRooms: 2,
  startingPricePerNight: 58,
});
const page = (
  ids: string[],
  nextCursor: string | null,
): ProviderSearchOutcome => ({
  kind: 'results',
  providers: ids.map(result),
  nextCursor,
});

function finish(state: ProviderPaging, outcome: ProviderSearchOutcome) {
  if (!state.request) throw new Error('Expected a pending request');
  return providerPaging(state, {
    type: 'reply',
    request: state.request,
    outcome,
  });
}

test('appends a page without duplicates, keeps order and stops at the end', () => {
  const first = finish(startProviderPaging(), page(['A', 'B'], 'page-two'));
  const pending = providerPaging(first, { type: 'more' });
  expect(pending.request?.cursor).toBe('page-two');
  expect(providerPaging(pending, { type: 'more' })).toBe(pending);
  const last = finish(pending, page(['B', 'C', 'C'], null));
  expect(last.view).toMatchObject({
    providers: ['A', 'B', 'C'].map(result),
    focusAfterAppend: 'C',
    nextCursor: null,
  });
  expect(providerPaging(last, { type: 'more' })).toBe(last);
});

test('starts a changed search at page one and ignores a reply from its predecessor', () => {
  const old = providerPaging(
    finish(startProviderPaging(), page(['A'], 'old')),
    { type: 'more' },
  );
  expect(old.request?.cursor).toBe('old');
  if (!old.request) throw new Error('Expected an old continuation');
  const fresh = startProviderPaging();
  expect(fresh).toEqual({
    view: { kind: 'loading' },
    request: { cursor: null },
  });
  expect(
    providerPaging(fresh, {
      type: 'reply',
      request: old.request,
      outcome: page(['B'], null),
    }),
  ).toBe(fresh);
  expect(finish(fresh, page(['C'], null)).view).toMatchObject({
    providers: [result('C')],
    nextCursor: null,
  });
});

test('preserves the list on an outage and retries the same cursor', () => {
  const pending = providerPaging(
    finish(startProviderPaging(), page(['A'], 'next')),
    { type: 'more' },
  );
  const failed = finish(pending, { kind: 'unavailable' });
  expect(failed.view).toMatchObject({
    providers: [result('A')],
    continuation: 'failed',
  });
  expect(providerPaging(failed, { type: 'more' }).request?.cursor).toBe('next');
  expect(finish(startProviderPaging(), { kind: 'unavailable' }).view).toEqual({
    kind: 'unavailable',
  });
});

test('requires a restart after a rejected or non-advancing cursor', () => {
  const pending = providerPaging(
    finish(startProviderPaging(), page(['A'], 'next')),
    { type: 'more' },
  );
  for (const outcome of [{ kind: 'invalid' } as const, page(['A'], 'next')]) {
    const expired = finish(pending, outcome);
    expect(expired.view).toMatchObject({
      providers: [result('A')],
      continuation: 'expired',
    });
    expect(providerPaging(expired, { type: 'more' })).toBe(expired);
    expect(providerPaging(expired, { type: 'restart' })).toEqual(
      startProviderPaging(),
    );
  }
});

test('a continuation with repeated IDs and a different cursor requires a restart', () => {
  const pending = providerPaging(
    finish(startProviderPaging(), page(['A'], 'next')),
    { type: 'more' },
  );
  expect(finish(pending, page(['a'], 'next-again')).view).toMatchObject({
    providers: [result('A')],
    continuation: 'expired',
  });
});
