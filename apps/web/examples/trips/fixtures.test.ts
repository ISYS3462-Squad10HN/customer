import { expect, test } from 'vitest';
import { fixtureService } from './fixtures';
import type { BookingGroup } from '../../src/features/trips/model/booking.types';
const signal = new AbortController().signal;
const list = (service: ReturnType<typeof fixtureService>, group: BookingGroup, cursor: string | null = null) => service.list({ group, cursor, limit: 20, signal });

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
