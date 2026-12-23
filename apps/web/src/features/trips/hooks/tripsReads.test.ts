import { expect, test, vi } from 'vitest';
import { useTrips } from './useTrips';
import { TripsMemory } from '../model/tripsMemory';
import { useBookingRead, useRecentOrders } from './useBookingRead';
import { BookingReadError } from '../services/bookingService';
import type { BookingService } from '../services/bookingService';
import type {
  Booking,
  BookingGroup,
  BookingPage,
} from '../model/booking.types';

const { state, effect } = vi.hoisted(() => ({
  state: vi.fn(),
  effect: vi.fn(),
}));
vi.mock('react', () => ({ useState: state, useEffect: effect }));

// Drive the real hook functions with deterministic state/effect scheduling.
// This tests request coordination, not React DOM rendering or browser focus.
function harness<T>(hook: () => T) {
  const slots: unknown[] = [];
  let index = 0;
  let previousDeps: readonly unknown[] | undefined;
  let cleanup: void | (() => void);
  function render() {
    index = 0;
    const pending: Array<() => void> = [];
    state.mockImplementation((initial: unknown) => {
      const slot = index++;
      if (!(slot in slots))
        slots[slot] = typeof initial === 'function' ? initial() : initial;
      return [
        slots[slot],
        (next: unknown) => {
          slots[slot] =
            typeof next === 'function'
              ? (next as (old: unknown) => unknown)(slots[slot])
              : next;
        },
      ];
    });
    effect.mockImplementation(
      (run: () => void | (() => void), deps: readonly unknown[]) => {
        if (
          !previousDeps ||
          deps.some((dep, i) => !Object.is(dep, previousDeps?.[i]))
        ) {
          pending.push(() => {
            cleanup?.();
            previousDeps = deps;
            cleanup = run();
          });
        }
      },
    );
    const value = hook();
    pending.forEach((run) => run());
    return value;
  }
  return { render, unmount: () => cleanup?.() };
}
async function settle() {
  await Promise.resolve();
  await Promise.resolve();
}
function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<T>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}
const order: Booking = {
  bookingId: '019af234-5100-7000-8d00-000000000002',
  providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
  roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-13',
  roomQuantity: 1,
  adults: 2,
  children: 0,
  status: 'PENDING_APPROVAL',
  paymentStatus: 'CAPTURED',
  currency: 'USD',
  amountMinor: 5500,
};
const next = { ...order, bookingId: '019af234-5100-7000-8d00-000000000003' };
const page = (items: Booking[], nextCursor: string | null): BookingPage => ({
  items,
  nextCursor,
});

test('retains completed pages across unmount, continues from the cursor and rejects a cursor replay', async () => {
  const list = vi
    .fn<BookingService['list']>()
    .mockResolvedValueOnce(page([order], 'a'))
    .mockResolvedValueOnce(page([next], 'b'))
    .mockResolvedValueOnce(page([{ ...order, bookingId: 'third' }], 'a'));
  const service = { list, detail: vi.fn<BookingService['detail']>() };
  const memory = new TripsMemory(service, 'login');
  let driver = harness(() => useTrips(service, 'PAST', memory));
  driver.render();
  await settle();
  driver.render().loadMore();
  driver.render();
  await settle();
  expect(driver.render().items).toEqual([order, next]);
  driver.unmount();
  driver = harness(() => useTrips(service, 'PAST', memory));
  expect(driver.render()).toMatchObject({
    items: [order, next],
    loading: false,
    hasMore: true,
  });
  expect(list).toHaveBeenCalledTimes(2);
  driver.render().loadMore();
  driver.render();
  await settle();
  expect(list.mock.calls.at(-1)?.[0].cursor).toBe('b');
  expect(driver.render()).toMatchObject({
    error: 'invalid',
    items: [order, next],
  });
  driver.unmount();
});

test('an aborted page cannot overwrite retained data after the list unmounts', async () => {
  const held = deferred<BookingPage>();
  const list = vi.fn<BookingService['list']>().mockReturnValue(held.promise);
  const service = { list, detail: vi.fn<BookingService['detail']>() };
  const memory = new TripsMemory(service, 'login');
  const driver = harness(() => useTrips(service, 'PAST', memory));
  driver.render();
  driver.unmount();
  held.resolve(page([order], null));
  await settle();
  expect(memory.read('PAST')).toBeUndefined();
});

test('advances an invalid-only page, retains the warning and retries the same cursor', async () => {
  const list = vi
    .fn<BookingService['list']>()
    .mockResolvedValueOnce(page([order], 'a'))
    .mockResolvedValueOnce({ ...page([], 'b'), partial: true })
    .mockResolvedValueOnce({ ...page([], 'a'), partial: true })
    .mockResolvedValueOnce(page([next], null))
    .mockRejectedValueOnce(new BookingReadError('invalid'))
    .mockResolvedValueOnce(page([order, next], null));
  const service = { list, detail: vi.fn<BookingService['detail']>() };
  const memory = new TripsMemory(service, 'login');
  const driver = harness(() => useTrips(service, 'PAST', memory));
  driver.render();
  await settle();
  driver.render().loadMore();
  driver.render();
  await settle();
  expect(driver.render()).toMatchObject({
    items: [order],
    partial: true,
    hasMore: true,
  });
  driver.render().loadMore();
  driver.render();
  await settle();
  expect(driver.render()).toMatchObject({
    items: [order],
    partial: true,
    error: 'invalid',
  });
  driver.render().retry();
  driver.render();
  await settle();
  expect(list.mock.calls.map(([request]) => request.cursor)).toEqual([
    null,
    'a',
    'b',
    'b',
  ]);
  expect(driver.render()).toMatchObject({
    items: [order, next],
    partial: true,
  });
  expect(memory.read('PAST')?.page.partial).toBe(true);
  driver.render().refresh();
  driver.render();
  await settle();
  expect(driver.render()).toMatchObject({
    items: [order, next],
    partial: true,
    error: 'invalid',
  });
  driver.render().retry();
  driver.render();
  await settle();
  expect(driver.render()).toMatchObject({
    items: [order, next],
    partial: false,
  });
  driver.unmount();
});

test('memory copies traversal arrays, forgets refreshed groups and discards all pages on refusal', () => {
  const service = { list: vi.fn(), detail: vi.fn() };
  const memory = new TripsMemory(service, 'login');
  const items = [order];
  const seen = ['a'];
  memory.write('PAST', page(items, 'b'), seen);
  items.length = 0;
  seen.length = 0;
  const saved = memory.read('PAST')!;
  expect(saved.page.items).toEqual([order]);
  expect(saved.seen).toEqual(['a']);
  saved.page.items.length = 0;
  saved.seen.length = 0;
  expect(memory.read('PAST')?.page.items).toEqual([order]);
  memory.forget('PAST');
  expect(memory.read('PAST')).toBeUndefined();
  memory.write('PAST', page([order], null), []);
  memory.group = 'PAST';
  memory.returnTo = order.bookingId;
  memory.refuse();
  memory.write('PAST', page([order], null), []);
  expect(memory.read('PAST')).toBeUndefined();
  expect(memory.group).toBe('PENDING_AND_ACTIVE');
  expect(memory.returnTo).toBeNull();
  expect(memory.refused).toBe(true);
});

test('loads server group, retries the same cursor, deduplicates and clears rows on refresh', async () => {
  const list = vi
    .fn<BookingService['list']>()
    .mockResolvedValueOnce(page([order], 'cursor'))
    .mockRejectedValueOnce(new BookingReadError('unavailable'))
    .mockResolvedValueOnce(page([order, next], null))
    .mockResolvedValueOnce(page([], null));
  const service = { list, detail: vi.fn<BookingService['detail']>() };
  const driver = harness(() => useTrips(service, 'NOT_REVIEWED'));
  const initial = driver.render();
  expect(initial.loading).toBe(true);
  initial.loadMore();
  await settle();
  const first = driver.render();
  expect(first.items).toEqual([order]);
  expect(first.hasMore).toBe(true);
  expect(list.mock.calls[0]?.[0]).toMatchObject({
    group: 'NOT_REVIEWED',
    cursor: null,
    limit: 20,
  });
  first.loadMore();
  first.loadMore();
  expect(driver.render()).toMatchObject({ loadingMore: true, items: [order] });
  await settle();
  const failed = driver.render();
  expect(failed).toMatchObject({
    error: 'unavailable',
    items: [order],
    loading: false,
  });
  failed.retry();
  driver.render();
  await settle();
  const recovered = driver.render();
  expect(recovered).toMatchObject({ items: [order, next], hasMore: false });
  expect(
    list.mock.calls.slice(1, 3).map(([request]) => request.cursor),
  ).toEqual(['cursor', 'cursor']);
  recovered.refresh();
  expect(driver.render()).toMatchObject({ items: [], loading: true });
  await settle();
  expect(driver.render()).toMatchObject({
    items: [],
    loading: false,
    error: undefined,
  });
  expect(list).toHaveBeenCalledTimes(4);
  driver.unmount();
});

test('discards a late response after refresh and aborts an unmounted request', async () => {
  const stale = deferred<BookingPage>();
  const later = deferred<BookingPage>();
  const list = vi
    .fn<BookingService['list']>()
    .mockReturnValueOnce(stale.promise)
    .mockResolvedValueOnce(page([next], null))
    .mockReturnValueOnce(later.promise);
  const service = { list, detail: vi.fn<BookingService['detail']>() };
  const driver = harness(() => useTrips(service, 'PENDING_AND_ACTIVE'));
  driver.render().refresh();
  driver.render();
  expect(list.mock.calls[0]?.[0].signal.aborted).toBe(true);
  await settle();
  stale.resolve(page([order], 'old'));
  await settle();
  const fresh = driver.render();
  expect(fresh.items).toEqual([next]);
  fresh.refresh();
  driver.render();
  driver.unmount();
  expect(list.mock.calls[2]?.[0].signal.aborted).toBe(true);
  later.reject(new Error('late failure'));
  await settle();
});

test.each(['unauthorized', 'not-found'] as const)(
  'removes previous results on %s during paging',
  async (kind) => {
    const list = vi
      .fn<BookingService['list']>()
      .mockResolvedValueOnce(page([order], 'cursor'))
      .mockRejectedValueOnce(new BookingReadError(kind));
    const service = { list, detail: vi.fn<BookingService['detail']>() };
    const driver = harness(() => useTrips(service, 'PAST'));
    driver.render();
    await settle();
    driver.render().loadMore();
    driver.render();
    await settle();
    const denied = driver.render();
    expect(denied).toMatchObject({
      items: [],
      error: kind,
      hasMore: false,
      loading: false,
    });
    denied.retry();
    expect(driver.render().items).toEqual([]);
    expect(list).toHaveBeenCalledTimes(2);
    driver.unmount();
  },
);

test('reads latest owned order, clears stale details on retry and handles unavailable evidence', async () => {
  const load = vi.fn<BookingService['detail']>();
  const reader = vi
    .fn<(signal: AbortSignal) => Promise<Booking>>()
    .mockResolvedValueOnce(order)
    .mockRejectedValueOnce(new BookingReadError('not-found'))
    .mockRejectedValueOnce(new Error('offline'))
    .mockResolvedValueOnce({ ...order, status: 'CONFIRMED' });
  load.mockImplementation((_id, signal) => reader(signal));
  const bound = (signal: AbortSignal) => load(order.bookingId, signal);
  const driver = harness(() => useBookingRead(bound));
  expect(driver.render()).toMatchObject({ loading: true, value: undefined });
  await settle();
  const first = driver.render();
  expect(first.value).toEqual(order);
  first.retry();
  expect(driver.render().value).toBeUndefined();
  await settle();
  const missing = driver.render();
  expect(missing).toMatchObject({
    error: 'not-found',
    value: undefined,
    loading: false,
  });
  missing.retry();
  driver.render();
  await settle();
  const offline = driver.render();
  expect(offline.error).toBe('unavailable');
  offline.retry();
  driver.render();
  await settle();
  expect(driver.render().value).toMatchObject({
    status: 'CONFIRMED',
    paymentStatus: 'CAPTURED',
  });
  driver.unmount();
});

test('changing the detail loader hides the old result and cancels the previous read', async () => {
  const old = deferred<Booking>();
  let load = vi
    .fn<(signal: AbortSignal) => Promise<Booking>>()
    .mockResolvedValueOnce(order)
    .mockReturnValueOnce(old.promise);
  const driver = harness(() => useBookingRead(load));
  driver.render();
  await settle();
  driver.render().retry();
  driver.render();
  const previous = load;
  load = vi
    .fn<(signal: AbortSignal) => Promise<Booking>>()
    .mockResolvedValue(next);
  expect(driver.render()).toMatchObject({ loading: true, value: undefined });
  expect(previous.mock.calls[1]?.[0].aborted).toBe(true);
  await settle();
  old.resolve(order);
  await settle();
  expect(driver.render().value).toEqual(next);
  driver.unmount();
});

test('recent discovery is absent from the production boundary; a supplied fixture can return empty', async () => {
  const service: BookingService = { list: vi.fn(), detail: vi.fn() };
  const driver = harness(() => useRecentOrders(service));
  expect(driver.render()).toMatchObject({
    loading: false,
    value: undefined,
    error: undefined,
  });
  service.recent = vi.fn(async () => []);
  expect(driver.render().loading).toBe(true);
  await settle();
  expect(driver.render()).toMatchObject({ value: [], loading: false });
  driver.unmount();
});

test('changing group or service starts at page one and ignores stale controls and replies', async () => {
  const stale = deferred<BookingPage>();
  const list = vi
    .fn<BookingService['list']>()
    .mockResolvedValueOnce(page([order], 'cursor-a'))
    .mockReturnValueOnce(stale.promise)
    .mockResolvedValueOnce(page([next], 'cursor-b'));
  let service: BookingService = { list, detail: vi.fn() };
  let group: BookingGroup = 'PENDING_AND_ACTIVE';
  const driver = harness(() => useTrips(service, group));
  driver.render();
  await settle();
  const first = driver.render();
  first.loadMore();
  driver.render();
  group = 'PAST';
  expect(driver.render()).toMatchObject({
    items: [],
    loading: true,
    loadingMore: false,
  });
  expect(list.mock.calls[1]?.[0].signal.aborted).toBe(true);
  expect(list.mock.calls[2]?.[0]).toMatchObject({
    group: 'PAST',
    cursor: null,
  });
  first.refresh();
  first.loadMore();
  await settle();
  stale.resolve(page([order], null));
  await settle();
  const latest = driver.render();
  expect(latest.items).toEqual([next]);
  expect(list).toHaveBeenCalledTimes(3);

  const replacement = vi
    .fn<BookingService['list']>()
    .mockResolvedValue(page([], null));
  service = { list: replacement, detail: vi.fn() };
  expect(driver.render()).toMatchObject({
    items: [],
    loading: true,
    hasMore: false,
  });
  expect(replacement.mock.calls[0]?.[0]).toMatchObject({
    group: 'PAST',
    cursor: null,
  });
  latest.loadMore();
  latest.refresh();
  await settle();
  expect(driver.render()).toMatchObject({ items: [], loading: false });
  expect(replacement).toHaveBeenCalledTimes(1);
  driver.unmount();
});

test('switching away and back to a detail loader cannot restore its old snapshot', async () => {
  const pending = deferred<Booking>();
  const first = vi
    .fn<(signal: AbortSignal) => Promise<Booking>>()
    .mockResolvedValueOnce(order)
    .mockReturnValueOnce(pending.promise);
  const other = deferred<Booking>();
  let load = first;
  const driver = harness(() => useBookingRead(load));
  driver.render();
  await settle();
  const prior = driver.render();
  expect(prior.value).toEqual(order);
  load = vi
    .fn<(signal: AbortSignal) => Promise<Booking>>()
    .mockReturnValue(other.promise);
  driver.render();
  load = first;
  expect(driver.render()).toMatchObject({ value: undefined, loading: true });
  prior.retry();
  other.resolve(next);
  await settle();
  expect(driver.render()).toMatchObject({ value: undefined, loading: true });
  pending.resolve(next);
  await settle();
  expect(driver.render().value).toEqual(next);
  expect(first).toHaveBeenCalledTimes(2);
  driver.unmount();
});

test('recent results reset when a replacement service shares the same loader', async () => {
  const pending = deferred<Booking[]>();
  const recent = vi
    .fn<(signal: AbortSignal) => Promise<Booking[]>>()
    .mockResolvedValueOnce([order])
    .mockReturnValueOnce(pending.promise);
  let service: BookingService = { list: vi.fn(), detail: vi.fn(), recent };
  const driver = harness(() => useRecentOrders(service));
  driver.render();
  await settle();
  expect(driver.render().value).toEqual([order]);
  service = { list: vi.fn(), detail: vi.fn(), recent };
  expect(driver.render()).toMatchObject({ value: undefined, loading: true });
  pending.resolve([]);
  await settle();
  expect(driver.render().value).toEqual([]);
  driver.unmount();
});

test('non-progressing pages fail visibly and refresh starts a new server-owned traversal', async () => {
  const list = vi
    .fn<BookingService['list']>()
    .mockResolvedValueOnce(page([order], 'cursor-a'))
    .mockResolvedValueOnce(page([order], 'cursor-b'))
    .mockResolvedValueOnce(page([next], null));
  const service = { list, detail: vi.fn<BookingService['detail']>() };
  const driver = harness(() => useTrips(service, 'PAST'));
  driver.render();
  await settle();
  driver.render().loadMore();
  driver.render();
  await settle();
  const failed = driver.render();
  expect(failed).toMatchObject({
    error: 'invalid',
    items: [order],
    hasMore: false,
    loading: false,
  });
  failed.loadMore();
  expect(list).toHaveBeenCalledTimes(2);
  failed.refresh();
  expect(driver.render()).toMatchObject({ items: [], loading: true });
  await settle();
  expect(driver.render()).toMatchObject({
    items: [next],
    error: undefined,
    hasMore: false,
  });
  expect(list.mock.calls[2]?.[0]).toMatchObject({
    group: 'PAST',
    cursor: null,
  });
  driver.unmount();
});

test('keeps the last valid page after an invalid refresh and clears it on denial', async () => {
  const list = vi
    .fn<BookingService['list']>()
    .mockResolvedValueOnce(page([order], 'old-cursor'))
    .mockRejectedValueOnce(new BookingReadError('invalid'))
    .mockRejectedValueOnce(new BookingReadError('unauthorized'));
  const service = { list, detail: vi.fn<BookingService['detail']>() };
  const driver = harness(() => useTrips(service, 'PENDING_AND_ACTIVE'));
  driver.render();
  await settle();
  driver.render().refresh();
  driver.render();
  await settle();
  expect(driver.render()).toMatchObject({
    items: [order],
    error: 'invalid',
    hasMore: false,
  });
  driver.render().retry();
  driver.render();
  await settle();
  expect(driver.render()).toMatchObject({ items: [], error: 'unauthorized' });
  expect(list.mock.calls.map(([request]) => request.cursor)).toEqual([
    null,
    null,
    null,
  ]);
  driver.unmount();
});

test('keeps the last valid order on an invalid retry and hides it on a missing response', async () => {
  const load = vi
    .fn<(signal: AbortSignal) => Promise<Booking>>()
    .mockResolvedValueOnce(order)
    .mockRejectedValueOnce(new BookingReadError('invalid'))
    .mockRejectedValueOnce(new BookingReadError('not-found'));
  const driver = harness(() => useBookingRead(load));
  driver.render();
  await settle();
  driver.render().retry();
  driver.render();
  await settle();
  expect(driver.render()).toMatchObject({
    value: undefined,
    retainedValue: order,
    error: 'invalid',
  });
  driver.render().retry();
  driver.render();
  await settle();
  expect(driver.render()).toMatchObject({
    value: undefined,
    error: 'not-found',
  });
  driver.unmount();
});
