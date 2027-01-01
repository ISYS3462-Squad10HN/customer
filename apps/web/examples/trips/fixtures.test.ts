import { expect, test } from 'vitest';
import { fixtureService } from './fixtures';
import type { BookingGroup } from '../../src/features/trips/model/booking.types';
const signal = new AbortController().signal;
const list = (service: ReturnType<typeof fixtureService>, group: BookingGroup, cursor: string | null = null) => service.list({ group, cursor, limit: 20, signal });

test('the example Seoul receipt and refund records use USD cents', async () => {
  const service = fixtureService('normal');
  const rows = await service.recent?.(signal);
  expect(rows?.find(row => row.paymentStatus === 'REFUND_PENDING')).toMatchObject({ currency: 'USD', amountMinor: 7000 });
  expect(rows?.find(row => row.paymentStatus === 'REFUND_FAILED')).toMatchObject({ currency: 'USD', amountMinor: 9000 });
  const receipt = await service.detail('019af234-5100-7000-8d00-000000000002', signal);
  expect(receipt).toMatchObject({ currency: 'USD', amountMinor: 14900 });
});

// Bound the traversal independently of the test runner's timeout. A broken
// fixture must fail immediately instead of spinning in resolved promises.
async function collectIds(service: ReturnType<typeof fixtureService>, group: BookingGroup) {
  const ids: string[] = [];
  const seen = new Set<string>();
  let cursor: string | null = null;
  for (let pageNumber = 0; pageNumber < 10; pageNumber++) {
    const page = await list(service, group, cursor);
    ids.push(...page.items.map(row => row.bookingId));
    if (page.nextCursor === null) return ids;
    if (seen.has(page.nextCursor)) throw new Error('Repeated fixture cursor: ' + page.nextCursor);
    seen.add(page.nextCursor);
    cursor = page.nextCursor;
  }
  throw new Error('Fixture pagination did not terminate within ten pages');
}

test('five active stays advance through three pages without repeating a cursor or booking', async () => {
  const service = fixtureService('normal', () => false, new Date('2026-11-23T14:59:59.999Z'));
  const group = 'PENDING_AND_ACTIVE';
  const first = await list(service, group);
  expect(first.nextCursor).toBe(group + ':2');
  const second = await list(service, group, first.nextCursor);
  expect(second.nextCursor).toBe(group + ':4');
  const third = await list(service, group, second.nextCursor);
  expect([first.items.length, second.items.length, third.items.length]).toEqual([2, 2, 1]);
  expect(third.nextCursor).toBeNull();
  const ids = await collectIds(service, group);
  expect(ids).toHaveLength(5);
  expect(new Set(ids).size).toBe(5);
  for (const cursor of ['PAST:2', group + ':0', group + ':1', group + ':02', group + ':6', group + ':NaN']) {
    await expect(list(service, group, cursor)).rejects.toMatchObject({ kind: 'invalid' });
  }
});

test('fixture returns separate assigned groups and supports load more', async () => {
  const service = fixtureService('normal');
  const first = await list(service, 'PENDING_AND_ACTIVE');
  const second = await list(service, 'PENDING_AND_ACTIVE', first.nextCursor);
  expect(first.items).toHaveLength(2);
  expect(second.items).toHaveLength(1);
  expect(second.nextCursor).toBeNull();
  const active = first.items.find(row => row.checkInDate === '2026-12-09');
  expect(active?.reviewEligibleFrom).toBe('2026-12-09');
  const unreviewed = await list(service, 'NOT_REVIEWED');
  const past = await list(service, 'PAST');
  expect(unreviewed.items[0]?.reviewId).toBeNull();
  expect(past.items[0]?.reviewId).toBeTruthy();
  const ids = [...first.items, ...second.items, ...unreviewed.items, ...past.items].map(row => row.bookingId);
  expect(new Set(ids).size).toBe(ids.length);
  await expect(list(service, 'PAST', first.nextCursor)).rejects.toMatchObject({ kind: 'invalid' });
});
test('refresh reads a simulated confirmation on the same order without changing payment', async () => {
  let confirmed = false;
  const service = fixtureService('normal', () => confirmed);
  const first = (await list(service, 'PENDING_AND_ACTIVE')).items[0];
  if (!first) throw new Error('Expected fixture order');
  expect(first.status).toBe('PENDING_APPROVAL');
  confirmed = true;
  const latest = await service.detail(first.bookingId, signal);
  expect(latest.bookingId).toBe(first.bookingId);
  expect(latest.status).toBe('CONFIRMED');
  expect(latest.paymentStatus).toBe(first.paymentStatus);
});
test('fixture exposes unresolved orders with no owner booking ID and distinct refunds', async () => {
  const service = fixtureService('normal');
  const recent = await service.recent?.(signal);
  expect(recent?.some(row => row.status === 'RECONCILING_PAYMENT' && row.providerBookingId === null)).toBe(true);
  expect(recent?.some(row => row.status === 'REJECTED' && row.paymentStatus === 'REFUND_PENDING')).toBe(true);
  expect(recent?.some(row => row.status === 'CANCELLED_BY_PROVIDER' && row.paymentStatus === 'REFUND_FAILED')).toBe(true);
});
test('fixture exposes empty and failure scenarios distinctly', async () => {
  expect(await list(fixtureService('empty'), 'PAST')).toEqual({ items: [], nextCursor: null });
  await expect(list(fixtureService('unavailable'), 'PAST')).rejects.toMatchObject({ kind: 'unavailable' });
  await expect(list(fixtureService('unauthorized'), 'PAST')).rejects.toMatchObject({ kind: 'unauthorized' });
});

test.each([
  ['2026-12-11T14:59:59.999Z', 'PENDING_AND_ACTIVE'],
  ['2026-12-11T15:00:00.000Z', 'NOT_REVIEWED'],
] as const)('unreviewed Seoul stay belongs only to %s boundary group %s', async (instant, expected) => {
  const service = fixtureService('normal', () => false, new Date(instant));
  const id = '019af234-5100-7000-8d00-000000000002';
  const memberships: BookingGroup[] = [];
  for (const group of ['PENDING_AND_ACTIVE', 'NOT_REVIEWED', 'PAST'] as const) {
    const ids = await collectIds(service, group);
    expect(new Set(ids).size).toBe(ids.length);
    if (ids.includes(id)) memberships.push(group);
  }
  expect(memberships).toEqual([expected]);
  const detail = await service.detail(id, signal);
  expect(detail.status).toBe('CONFIRMED');
  expect(detail.paymentStatus).toBe('CAPTURED');
});

test.each([
  ['2026-11-23T14:59:59.999Z', 'PENDING_AND_ACTIVE'],
  ['2026-11-23T15:00:00.000Z', 'PAST'],
] as const)('reviewed Tokyo stay at %s belongs only to %s', async (instant, expected) => {
  const service = fixtureService('normal', () => false, new Date(instant));
  const id = '019af234-5100-7000-8d00-000000000005';
  const memberships: BookingGroup[] = [];
  for (const group of ['PENDING_AND_ACTIVE', 'NOT_REVIEWED', 'PAST'] as const) {
    const ids = await collectIds(service, group);
    expect(new Set(ids).size).toBe(ids.length);
    if (ids.includes(id)) memberships.push(group);
  }
  expect(memberships).toEqual([expected]);
  expect((await service.detail(id, signal)).reviewId).toBeTruthy();
});

test('passing checkout does not invent an owner decision for an unresolved stay', async () => {
  const service = fixtureService('normal', () => false, new Date('2027-01-15T15:00:00Z'));
  const id = '019af234-5100-7000-8d00-000000000001';
  expect((await service.detail(id, signal)).status).toBe('PENDING_APPROVAL');
  expect((await service.recent?.(signal))?.find(row => row.bookingId === id)?.paymentStatus).toBe('CAPTURED');
});
