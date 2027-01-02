import { expect, test, vi } from 'vitest';
import { createAuthenticatedGet } from '../../sign-in/session';
import { BookingReadError, createBookingService } from './bookingService';
import { mergeBookingPage } from '../hooks/paging';
import type { Booking } from '../model/booking.types';

const order: Booking = {
  bookingId: '019af234-5100-7000-8d00-000000000002',
  providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
  roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-13',
  roomQuantity: 1,
  adults: 2,
  children: 0,
  status: 'RECONCILING_DISPATCH',
  paymentStatus: 'CAPTURED',
  currency: 'KRW',
  amountMinor: 55000,
};
const signal = new AbortController().signal;

test('sends server-owned group and opaque cursor without client regrouping', async () => {
  const get = vi.fn(async () =>
    Response.json({ items: [order], nextCursor: 'next+/=' }),
  );
  const service = createBookingService(get);
  const result = await service.list({
    group: 'NOT_REVIEWED',
    cursor: 'old+/=',
    limit: 20,
    signal,
  });
  expect(result.items[0]?.bookingId).toBe(order.bookingId);
  expect(result.nextCursor).toBe('next+/=');
  expect(get).toHaveBeenCalledWith(
    '/api/bookings?group=NOT_REVIEWED&limit=20&cursor=old%2B%2F%3D',
    signal,
  );
  expect(service.recent).toBeUndefined();
});
test('loads details using CP order identity even with no provider reference', async () => {
  const get = vi.fn(async () => Response.json(order));
  expect(
    (await createBookingService(get).detail(order.bookingId, signal))
      .providerBookingId,
  ).toBeUndefined();
  expect(get).toHaveBeenCalledWith(`/api/bookings/${order.bookingId}`, signal);
  await expect(
    createBookingService(get).detail(order.roomId, signal),
  ).rejects.toMatchObject({ kind: 'invalid' });
  await expect(
    createBookingService(get).detail('../other', signal),
  ).rejects.toMatchObject({ kind: 'invalid' });
});
test('looks up the same owned order from a mixed-case UUID link', async () => {
  const get = vi.fn(async () => Response.json(order));
  const booking = await createBookingService(get).detail(
    '019aF234-5100-7000-8D00-000000000002',
    signal,
  );
  expect(booking.bookingId).toBe(order.bookingId);
  expect(get).toHaveBeenCalledWith(`/api/bookings/${order.bookingId}`, signal);
});
test.each([
  [400, 'invalid'],
  [401, 'unauthorized'],
  [404, 'not-found'],
  [503, 'unavailable'],
  [429, 'unavailable'],
])('distinguishes HTTP %s from empty results', async (status, kind) => {
  const service = createBookingService(
    async () => new Response(null, { status: Number(status) }),
  );
  await expect(service.detail(order.bookingId, signal)).rejects.toMatchObject({
    kind,
  });
});
test('distinguishes malformed and unavailable data from an empty successful page', async () => {
  const request = { group: 'PAST', cursor: null, limit: 20, signal } as const;
  const list = (value: unknown) =>
    createBookingService(async () => Response.json(value)).list(request);
  expect(await list({ items: [], nextCursor: null })).toEqual({
    items: [],
    nextCursor: null,
  });
  expect(await list({ items: [null], nextCursor: null })).toEqual({
    items: [],
    nextCursor: null,
    partial: true,
  });
  await expect(list({ items: [], nextCursor: 3 })).rejects.toMatchObject({
    kind: 'invalid',
  });
  await expect(
    createBookingService(async () => new Response('bad JSON')).list(request),
  ).rejects.toMatchObject({ kind: 'invalid' });
  await expect(
    createBookingService(async () => {
      throw new Error('offline');
    }).list(request),
  ).rejects.toMatchObject({ kind: 'unavailable' });
  await expect(
    createBookingService(async () => Response.json({})).list({
      ...request,
      limit: 0,
    }),
  ).rejects.toMatchObject({ kind: 'invalid' });
});
test('keeps validated siblings and the server cursor on a partial page', async () => {
  const list = createBookingService(async () =>
    Response.json({
      items: [{ ...order, amountMinor: -1 }, order],
      nextCursor: 'continue',
    }),
  ).list;
  await expect(
    list({ group: 'PAST', cursor: null, limit: 20, signal }),
  ).resolves.toEqual({
    items: [order],
    nextCursor: 'continue',
    partial: true,
  });
});
test('deduplicates repeated IDs and rejects cursor loops', () => {
  const next = { ...order, bookingId: order.roomId };
  expect(
    mergeBookingPage(
      [order],
      { items: [order, next, next], nextCursor: 'b' },
      'a',
      [],
    ),
  ).toEqual([order, next]);
  expect(() =>
    mergeBookingPage([], { items: [], nextCursor: 'a' }, 'a', []),
  ).toThrow();
  expect(() =>
    mergeBookingPage([], { items: [], nextCursor: 'a' }, 'b', ['a']),
  ).toThrow();
  expect(
    mergeBookingPage([], { items: [], nextCursor: null }, 'b', ['a']),
  ).toEqual([]);
});

test('does not decode a foreign or missing booking error body as order data', async () => {
  const get = vi.fn(async () =>
    Response.json(
      { ...order, providerName: 'Private fixture' },
      { status: 404 },
    ),
  );
  const service = createBookingService(get);
  await expect(service.detail(order.bookingId, signal)).rejects.toMatchObject({
    kind: 'not-found',
    message: 'not-found',
  });
  await expect(service.detail(order.roomId, signal)).rejects.toMatchObject({
    kind: 'not-found',
    message: 'not-found',
  });
  expect(get).toHaveBeenCalledTimes(2);
});

test('fresh session requests only pinned grouped reads and exposes no discovery adapter', async () => {
  const get = vi.fn(async () => Response.json({ items: [], nextCursor: null }));
  const service = createBookingService(get);
  for (const group of ['PENDING_AND_ACTIVE', 'NOT_REVIEWED', 'PAST'] as const) {
    await expect(
      service.list({ group, cursor: null, limit: 20, signal }),
    ).resolves.toEqual({ items: [], nextCursor: null });
  }
  expect(get.mock.calls).toEqual([
    ['/api/bookings?group=PENDING_AND_ACTIVE&limit=20', signal],
    ['/api/bookings?group=NOT_REVIEWED&limit=20', signal],
    ['/api/bookings?group=PAST&limit=20', signal],
  ]);
  expect(service.recent).toBeUndefined();
});

test('known unresolved order ignores server-only checkout metadata', async () => {
  const get = vi.fn(async () =>
    Response.json({
      ...order,
      status: 'RECONCILING_PAYMENT',
      paymentStatus: 'PROCESSING',
      stripeReference: 'synthetic-processor-reference',
      idempotencyKey: 'synthetic-replay-key',
      paymentCredentials: 'synthetic-credential',
      customerId: 'synthetic-customer',
    }),
  );
  const result = await createBookingService(get).detail(
    order.bookingId,
    signal,
  );
  expect(result).toMatchObject({
    bookingId: order.bookingId,
    status: 'RECONCILING_PAYMENT',
    paymentStatus: 'PROCESSING',
  });
  for (const field of [
    'stripeReference',
    'idempotencyKey',
    'paymentCredentials',
    'customerId',
  ]) {
    expect(result).not.toHaveProperty(field);
  }
  expect(get.mock.calls).toEqual([
    [`/api/bookings/${order.bookingId}`, signal],
  ]);
});

test('fails closed on gateway refusal without decoding resource details', async () => {
  const get = vi.fn(async () => Response.json(order, { status: 403 }));
  const service = createBookingService(get);
  await expect(service.detail(order.bookingId, signal)).rejects.toMatchObject({
    kind: 'not-found',
    message: 'not-found',
  });
  await expect(
    service.list({ group: 'PAST', cursor: null, limit: 20, signal }),
  ).rejects.toMatchObject({ kind: 'unauthorized' });
});

test('rejects unexpected success codes and oversized pages', async () => {
  const request = { group: 'PAST', cursor: null, limit: 1, signal } as const;
  const oversized = createBookingService(async () =>
    Response.json({ items: [order, order], nextCursor: null }),
  );
  await expect(oversized.list(request)).rejects.toMatchObject({
    kind: 'invalid',
  });
  const accepted = createBookingService(async () =>
    Response.json(order, { status: 202 }),
  );
  await expect(accepted.detail(order.bookingId, signal)).rejects.toMatchObject({
    kind: 'invalid',
  });
});

test('validates group and cursor before dispatch and rejects empty continuation cursors', async () => {
  const request = { group: 'PAST', cursor: null, limit: 20, signal } as const;
  const get = vi.fn(async () =>
    Response.json({ items: [order], nextCursor: '' }),
  );
  const service = createBookingService(get);
  await expect(
    service.list({ ...request, group: 'invalid' as typeof request.group }),
  ).rejects.toMatchObject({ kind: 'invalid' });
  await expect(service.list({ ...request, cursor: '' })).rejects.toMatchObject({
    kind: 'invalid',
  });
  expect(get).not.toHaveBeenCalled();
  await expect(service.list(request)).rejects.toMatchObject({
    kind: 'invalid',
  });
});

test('rejects malformed UUID and currency values with trailing newlines', async () => {
  const get = vi.fn(async () => Response.json(order));
  await expect(
    createBookingService(get).detail(order.bookingId + '\n', signal),
  ).rejects.toMatchObject({ kind: 'invalid' });
  expect(get).not.toHaveBeenCalled();
  for (const malformed of [
    { ...order, providerId: order.providerId + '\n' },
    { ...order, currency: 'KRW\n' },
  ]) {
    await expect(
      createBookingService(async () => Response.json(malformed)).detail(
        order.bookingId,
        signal,
      ),
    ).rejects.toMatchObject({ kind: 'invalid' });
  }
});

test('rejects non-JSON and redirected success responses', async () => {
  const redirected = Response.json(order);
  Object.defineProperty(redirected, 'redirected', { value: true });
  for (const response of [new Response(JSON.stringify(order)), redirected]) {
    await expect(
      createBookingService(async () => response).detail(
        order.bookingId,
        signal,
      ),
    ).rejects.toMatchObject({ kind: 'invalid' });
  }
  await expect(
    createBookingService(
      async () =>
        new Response('malformed', {
          headers: { 'content-type': 'application/json' },
        }),
    ).detail(order.bookingId, signal),
  ).rejects.toMatchObject({ kind: 'invalid' });
});

test('aborted reads do not dispatch or return old account responses', async () => {
  const controller = new AbortController();
  controller.abort();
  const get = vi.fn(async () => Response.json(order));
  await expect(
    createBookingService(get).detail(order.bookingId, controller.signal),
  ).rejects.toMatchObject({ kind: 'unavailable' });
  expect(get).not.toHaveBeenCalled();
  const duringRead = new AbortController();
  const service = createBookingService(async () => {
    duringRead.abort();
    return Response.json(order);
  });
  await expect(
    service.detail(order.bookingId, duringRead.signal),
  ).rejects.toMatchObject({ kind: 'unavailable' });
  const duringParse = new AbortController();
  const response = Response.json(order);
  vi.spyOn(response, 'json').mockImplementation(async () => {
    duringParse.abort();
    return order;
  });
  await expect(
    createBookingService(async () => response).detail(
      order.bookingId,
      duringParse.signal,
    ),
  ).rejects.toMatchObject({ kind: 'unavailable' });
});

test('rejects non-progressing continuation pages without rejecting a valid terminal duplicate', () => {
  expect(() =>
    mergeBookingPage([order], { items: [order], nextCursor: 'new' }, 'old', []),
  ).toThrow();
  expect(() =>
    mergeBookingPage([], { items: [], nextCursor: 'new' }, null, []),
  ).toThrow();
  expect(
    mergeBookingPage([order], { items: [order], nextCursor: null }, 'old', []),
  ).toEqual([order]);
});

test.each(['list', 'detail'] as const)(
  'validates the %s response after the same session renews',
  async (operation) => {
    let token = 'expired-token';
    const store = {
      getAccessToken: () => token,
      getSessionKey: () => 'same-login',
    };
    let paymentStatus: Booking['paymentStatus'] = 'PROCESSING';
    const send = vi.fn<typeof fetch>(async (_url, init) => {
      if (
        new Headers(init?.headers).get('Authorization') ===
        'Bearer expired-token'
      )
        return new Response(null, { status: 401 });
      const record = { ...order, status: 'AWAITING_PROVIDER', paymentStatus };
      return Response.json(
        operation === 'list' ? { items: [record], nextCursor: null } : record,
      );
    });
    const refresh = vi.fn(async () => {
      token = 'renewed-token';
      return 'refreshed' as const;
    });
    const service = createBookingService(
      createAuthenticatedGet(store, refresh, send),
    );
    const read = () =>
      operation === 'list'
        ? service.list({
            group: 'PENDING_AND_ACTIVE',
            cursor: null,
            limit: 20,
            signal,
          })
        : service.detail(order.bookingId, signal);

    if (operation === 'list')
      await expect(read()).resolves.toEqual({
        items: [],
        nextCursor: null,
        partial: true,
      });
    else await expect(read()).rejects.toMatchObject({ kind: 'invalid' });
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(
      send.mock.calls.map(([, init]) =>
        new Headers(init?.headers).get('Authorization'),
      ),
    ).toEqual(['Bearer expired-token', 'Bearer renewed-token']);

    paymentStatus = 'CAPTURED';
    const expected = {
      status: 'AWAITING_PROVIDER',
      paymentStatus,
      bookingId: order.bookingId,
    };
    await expect(read()).resolves.toMatchObject(
      operation === 'list' ? { items: [expected] } : expected,
    );
    expect(refresh).toHaveBeenCalledTimes(1);
  },
);

test.each(['AWAITING_PROVIDER', 'CONFIRMED'] as const)(
  'checks %s payment state on both list and detail reads',
  async (status) => {
    let payload: Booking = {
      ...order,
      status,
      paymentStatus: 'PROCESSING',
    };
    const service = createBookingService(async (path) =>
      Response.json(
        path.includes('?') ? { items: [payload], nextCursor: null } : payload,
      ),
    );
    const list = () =>
      service.list({
        group: 'PENDING_AND_ACTIVE',
        cursor: null,
        limit: 20,
        signal,
      });
    const detail = () => service.detail(order.bookingId, signal);
    for (const paymentStatus of [
      'PROCESSING',
      'REQUIRES_ACTION',
      'AUTHORIZED',
      'FAILED',
    ] as const) {
      payload = { ...payload, paymentStatus };
      await expect(list()).resolves.toEqual({
        items: [],
        nextCursor: null,
        partial: true,
      });
      await expect(detail()).rejects.toEqual(new BookingReadError('invalid'));
    }

    // Booking reads reflect the current payment, including changes after capture.
    for (const paymentStatus of ['CAPTURED', 'REFUND_PENDING'] as const) {
      payload = { ...payload, paymentStatus };
      await expect(list()).resolves.toMatchObject({ items: [payload] });
      await expect(detail()).resolves.toMatchObject(payload);
    }
  },
);
