// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { CustomerPortal } from './CustomerPortal';
import { PortalRoot } from './PortalRoot';
import { portalSession } from '../features/sign-in/session';
import type { ApiRequest } from '../shared/http';
import { createBookingService } from '../features/trips/services/bookingService';
import { cancellationKey } from '../features/trips/services/cancellation';
import type { Booking } from '../features/trips/model/booking.types';
import type { SuggestionSource } from '../features/event-suggestions/SuggestionHistory';

const id = '019af234-5100-7000-8d00-000000000002';
const customer = '019af234-5100-7000-8d00-000000000001';
const other = '019af234-5100-7000-8d00-000000000003';
const orderPath = '/api/bookings/' + id;
const cancelPath = orderPath + '/cancellation-requests';
const original: Booking = {
  bookingId: id,
  providerId: '019af234-5100-7000-8d00-000000000004',
  roomId: '019af234-5100-7000-8d00-000000000005',
  providerName: 'Synthetic hotel',
  checkInDate: '2027-02-01',
  checkOutDate: '2027-02-03',
  roomQuantity: 1,
  adults: 2,
  children: 0,
  status: 'CONFIRMED',
  paymentStatus: 'CAPTURED',
  currency: 'JPY',
  amountMinor: 12000,
};
const host = document.createElement('main');
let root: ReturnType<typeof createRoot>;
let currentKey: string;
let detail: () => Response | Promise<Response>;
let post: () => Response | Promise<Response>;
let request: ReturnType<typeof vi.fn<ApiRequest>>;
let bookings: ReturnType<typeof createBookingService>;
let invalidate: (() => void) | undefined;
let source: SuggestionSource;

function ack(bookingId = id) {
  return Response.json(
    { bookingId, status: 'CANCELLATION_REQUESTED' },
    { status: 202 },
  );
}
function button(label: string) {
  return [...host.querySelectorAll('button')].find(
    (e) => e.textContent === label,
  );
}
async function click(label: string) {
  const target = button(label);
  expect(target).toBeDefined();
  await act(async () => target!.click());
}
async function render(owner = customer, key = 'first') {
  currentKey = key;
  await act(async () =>
    root.render(
      <StrictMode>
        <CustomerPortal
          session={{
            status: 'signed-in',
            sessionKey: key,
            admin: false,
            premium: false,
            customerId: owner,
            isCurrent: () => currentKey === key,
            request,
            bookings,
            inboxSource: source,
          }}
        />
      </StrictMode>,
    ),
  );
}
async function reload(owner = customer, key = 'new-login') {
  await act(async () => root.unmount());
  root = createRoot(host);
  await render(owner, key);
}
function writes() {
  return request.mock.calls
    .filter(([path, init]) => path === cancelPath && init.method === 'POST')
    .map(([, init]) => ({
      body: init.body,
      key: new Headers(init.headers).get('Idempotency-Key'),
    }));
}
function reads() {
  return request.mock.calls.filter(
    ([path, init]) => path === orderPath && init.method !== 'POST',
  ).length;
}

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  // jsdom does not implement native dialog focus or dismissal.
  Object.defineProperties(HTMLDialogElement.prototype, {
    showModal: {
      configurable: true,
      value(this: HTMLDialogElement) {
        this.open = true;
      },
    },
    close: {
      configurable: true,
      value(this: HTMLDialogElement) {
        this.open = false;
      },
    },
  });
  sessionStorage.clear();
  document.body.append(host);
  history.replaceState(null, '', '/trips/' + id);
  root = createRoot(host);
  detail = () => Response.json(original);
  post = () => ack();
  request = vi.fn<ApiRequest>(async (path, options) => {
    options.signal?.throwIfAborted();
    if (path === orderPath) return detail();
    if (path === cancelPath && options.method === 'POST') return post();
    throw new Error('Unexpected fixture request: ' + path);
  });
  bookings = createBookingService((path, signal) => request(path, { signal }));
  source = {
    load: async () => [],
    subscribe: (notify) => {
      invalidate = notify;
      return () => {
        if (invalidate === notify) invalidate = undefined;
      };
    },
  };
});
afterEach(async () => {
  await act(async () => root.unmount());
  vi.useRealTimers();
  portalSession.signOut();
  vi.unstubAllGlobals();
  host.remove();
  history.replaceState(null, '', '/');
});

test('normal signed-in Trips confirms one intent, then a stale detail and reload cannot create a new one', async () => {
  await render();
  expect(host.textContent).not.toContain('Simulate a response');
  expect(
    host.querySelector<HTMLDialogElement>('.trips-cancellation-dialog')?.open,
  ).toBe(false);
  await click('Request cancellation');
  expect(
    host.querySelector<HTMLDialogElement>('.trips-cancellation-dialog')?.open,
  ).toBe(true);
  await click('Keep my stay');
  expect(
    host.querySelector<HTMLDialogElement>('.trips-cancellation-dialog')?.open,
  ).toBe(false);
  expect(writes()).toHaveLength(0);

  await click('Request cancellation');
  const send = button('Send request')!;
  await act(async () => {
    send.click();
    send.click();
  });
  expect(writes()).toEqual([{ body: '{}', key: expect.any(String) }]);
  expect(host.textContent).toContain('Cancellation requested.');
  expect(host.textContent).not.toContain('Refunded');
  expect(host.textContent).not.toContain('Cancelled by customer');
  expect(host.ownerDocument.activeElement?.textContent).toBe('Order details');
  await reload();
  expect(writes()).toHaveLength(1);
  expect(host.textContent).toContain('Cancellation requested.');
  expect(button('Request cancellation')).toBeUndefined();
  expect(button('Retry cancellation request')).toBeUndefined();
});

test.each(['lost', 'wrong order', 'conflict', 'redirected'] as const)(
  'a %s response recovers through an owned read and explicit same-key retry',
  async (failure) => {
    post = () => {
      if (failure === 'lost') throw new TypeError('Failed to fetch');
      if (failure === 'redirected') {
        const response = ack();
        Object.defineProperty(response, 'redirected', { value: true });
        return response;
      }
      if (failure === 'wrong order') return ack(other);
      return new Response(null, { status: 409 });
    };
    await render();
    const before = reads();
    await click('Request cancellation');
    await click('Send request');
    expect(writes()).toHaveLength(1);
    expect(reads()).toBeGreaterThan(before);
    expect(host.textContent).not.toContain('Cancellation requested.');
    await reload();
    expect(writes()).toHaveLength(1);
    post = () => ack();
    await click('Retry cancellation request');
    await click('Send request');
    expect(writes()).toHaveLength(2);
    expect(writes()[1]).toEqual(writes()[0]);
  },
);

test('booking and refund states only change after an owned read, and duplicate notice hints coalesce', async () => {
  vi.useFakeTimers();
  await render();
  await click('Request cancellation');
  await click('Send request');
  detail = () =>
    Response.json({
      ...original,
      status: 'CANCELLED_BY_PROVIDER',
      paymentStatus: 'REFUND_PENDING',
    });
  const before = reads();
  invalidate!();
  invalidate!();
  invalidate!();
  await act(async () => vi.advanceTimersByTime(500));
  expect(reads()).toBe(before + 1);
  expect(host.textContent).toContain('Cancelled by provider');
  expect(host.textContent).toContain('Refund pending');
  expect(host.textContent).not.toContain('Refunded');
  detail = () =>
    Response.json({
      ...original,
      status: 'CANCELLED_BY_PROVIDER',
      paymentStatus: 'REFUNDED',
    });
  invalidate!();
  await act(async () => vi.advanceTimersByTime(500));
  expect(host.textContent).toContain('Refunded');
  expect(writes()).toHaveLength(1);
});

test('an already pending owned read locks a separate intent even if a stale confirmed read follows it', async () => {
  detail = () =>
    Response.json({ ...original, status: 'CANCELLATION_REQUESTED' });
  await render();
  expect(host.textContent).toContain('Cancellation requested.');
  detail = () => Response.json(original);
  await click('Refresh order status');
  expect(button('Request cancellation')).toBeUndefined();
  expect(writes()).toHaveLength(0);
});

test('a pending write cannot render again in a replacement session or expose a foreign order', async () => {
  let reply!: (response: Response) => void;
  post = () =>
    new Promise((resolve) => {
      reply = resolve;
    });
  await render();
  await click('Request cancellation');
  await click('Send request');
  expect(writes()).toHaveLength(1);
  detail = () => new Response(null, { status: 404 });
  await render(other, 'replacement');
  await act(async () => reply(ack()));
  expect(host.textContent).not.toContain('Synthetic hotel');
  expect(host.textContent).not.toContain('Cancellation requested.');
  expect(button('Request cancellation')).toBeUndefined();
  expect(writes()).toHaveLength(1);
});

test('payment still being reconciled cannot start a cancellation', async () => {
  detail = () =>
    Response.json({
      ...original,
      status: 'RECONCILING_PAYMENT',
      paymentStatus: 'PROCESSING',
    });
  await render();
  expect(host.textContent).toContain('Checking payment outcome');
  expect(button('Request cancellation')).toBeUndefined();
  expect(writes()).toHaveLength(0);
});

test('a refused write refreshes through the normal signed-in route and clears stale order data', async () => {
  await render();
  post = () => {
    detail = () => new Response(null, { status: 401 });
    return new Response(null, { status: 401 });
  };
  await click('Request cancellation');
  await click('Send request');
  expect(host.textContent).not.toContain('Synthetic hotel');
  expect(host.textContent).not.toContain('Cancellation requested.');
  expect(button('Request cancellation')).toBeUndefined();
  expect(writes()).toHaveLength(1);
});

test('the fallback polls only the owned read and stops after four attempts', async () => {
  vi.useFakeTimers();
  await render();
  await click('Request cancellation');
  await click('Send request');
  const before = reads();
  for (let attempt = 0; attempt < 4; attempt++)
    await act(async () => vi.advanceTimersByTime(2000));
  expect(reads()).toBe(before + 4);
  await act(async () => vi.advanceTimersByTime(10000));
  expect(reads()).toBe(before + 4);
  expect(writes()).toHaveLength(1);
});

test('PortalRoot preserves payment recovery and lets a confirmed stay request cancellation', async () => {
  detail = () =>
    Response.json({
      ...original,
      status: 'RECONCILING_PAYMENT',
      paymentStatus: 'PROCESSING',
      paymentId: other,
    });
  vi.stubGlobal('matchMedia', () => ({
    matches: true,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>(async (input, init) => {
      const path = String(input);
      if (path === orderPath || path === cancelPath)
        return request(path, {
          headers: init?.headers,
          body: init?.body,
          signal: init?.signal ?? undefined,
          method: init?.method === 'POST' ? 'POST' : 'GET',
        });
      return new Response(null, { status: 503 });
    }),
  );
  portalSession.signIn({
    accessToken: 'synthetic-trips-session',
    expiresInSeconds: 900,
    customerId: customer,
    role: 'CUSTOMER',
  });
  await act(async () => root.render(<PortalRoot />));
  const paymentRecovery = host.querySelector(
    'main a[href="/checkout?reconcile=' + id + '"]',
  );
  expect(paymentRecovery?.textContent).toBe('Check payment in Checkout');
  expect(button('Request cancellation')).toBeUndefined();

  detail = () => Response.json(original);
  await click('Refresh order status');
  expect(paymentRecovery?.isConnected).toBe(false);
  await click('Request cancellation');
  await click('Send request');
  expect(writes()).toEqual([{ body: '{}', key: expect.any(String) }]);
  const [, init] = request.mock.calls.find(([path]) => path === cancelPath)!;
  expect(new Headers(init.headers).get('Authorization')).toBe(
    'Bearer synthetic-trips-session',
  );
  expect(host.textContent).toContain('Cancellation requested.');
});

test('a notice that removes cancellation eligibility dismisses the dialog and restores focus', async () => {
  vi.useFakeTimers();
  await render();
  await click('Request cancellation');
  expect(host.querySelector('dialog')?.open).toBe(true);

  detail = () =>
    Response.json({ ...original, status: 'CANCELLED_BY_PROVIDER' });
  invalidate!();
  await act(async () => vi.advanceTimersByTime(500));

  expect(host.querySelector('dialog')?.open).toBe(false);
  expect(host.ownerDocument.activeElement?.textContent).toBe('Order details');
  expect(button('Request cancellation')).toBeUndefined();
  expect(writes()).toHaveLength(0);
});

test.each(['damaged', 'blocked'] as const)(
  'a %s intent store after opening the dialog refuses to dispatch a cancellation',
  async (failure) => {
    await render();
    await click('Request cancellation');
    const storage =
      failure === 'blocked'
        ? vi.spyOn(Storage.prototype, 'setItem').mockImplementationOnce(() => {
            throw new DOMException(
              'Storage is unavailable',
              'QuotaExceededError',
            );
          })
        : undefined;
    if (!storage) sessionStorage.setItem(cancellationKey(customer, id), '{');
    try {
      await click('Send request');
      expect(writes()).toHaveLength(0);
      expect(host.textContent).toContain(
        'This browser could not keep a safe cancellation retry.',
      );
      expect(button('Request cancellation')).toBeUndefined();
    } finally {
      storage?.mockRestore();
    }
  },
);

test('grouped Trips coalesces notice hints into an owned refresh and restores list focus', async () => {
  vi.useFakeTimers();
  history.replaceState(null, '', '/trips');
  let items = [original];
  request.mockImplementation(async (path) => {
    if (path.startsWith('/api/bookings?'))
      return Response.json({ items, nextCursor: null });
    return new Response(null, { status: 503 });
  });
  await render();
  const listReads = () =>
    request.mock.calls.filter(([path]) => path.startsWith('/api/bookings?'))
      .length;
  const before = listReads();
  const opener = host.querySelector<HTMLButtonElement>('[data-trip-open]')!;
  expect(opener).toBeDefined();
  opener.focus();
  items = [];
  invalidate!();
  invalidate!();
  await act(async () => vi.advanceTimersByTime(500));
  expect(listReads()).toBe(before + 1);
  expect(host.textContent).toContain('No bookings in this group.');
  expect(host.ownerDocument.activeElement?.textContent).toBe(
    'Pending and active',
  );
  expect(writes()).toHaveLength(0);
});

test('background order refresh restores a disappearing control but never steals outside focus', async () => {
  vi.useFakeTimers();
  await render();
  const refresh = button('Refresh order status')!;
  refresh.focus();
  invalidate!();
  await act(async () => vi.advanceTimersByTime(500));
  expect(host.ownerDocument.activeElement?.textContent).toBe('Order details');

  const close = button('Close details')!;
  close.focus();
  invalidate!();
  await act(async () => vi.advanceTimersByTime(500));
  expect(host.ownerDocument.activeElement).toBe(close);

  const back = [...host.querySelectorAll('a')].find(
    (link) => link.textContent === 'Back to Trips',
  )!;
  back.focus();
  invalidate!();
  await act(async () => vi.advanceTimersByTime(500));
  expect(host.ownerDocument.activeElement).toBe(back);
});

test.each(['before switching', 'after switching'] as const)(
  'a pre-notice list response completed %s cannot repopulate the invalidated group cache',
  async (timing) => {
    vi.useFakeTimers();
    history.replaceState(null, '', '/trips');
    let fresh = false;
    const pending: Array<(response: Response) => void> = [];
    const isActiveGroup = (path: string) =>
      path.startsWith('/api/bookings?') &&
      path.includes('group=PENDING_AND_ACTIVE');
    request.mockImplementation(async (path) => {
      if (isActiveGroup(path) && !fresh)
        return new Promise((resolve) => pending.push(resolve));
      if (path.startsWith('/api/bookings?'))
        return Response.json({ items: [], nextCursor: null });
      return new Response(null, { status: 503 });
    });
    await render();
    expect(pending.length).toBeGreaterThan(0);
    const before = request.mock.calls.filter(([path]) =>
      isActiveGroup(path),
    ).length;
    invalidate!();
    const completeOld = async () => {
      await act(async () => {
        pending.forEach((resolve) =>
          resolve(Response.json({ items: [original], nextCursor: null })),
        );
      });
    };
    if (timing === 'before switching') await completeOld();
    await click('Not reviewed');
    if (timing === 'after switching') await completeOld();
    fresh = true;
    await click('Pending and active');
    // StrictMode may dispatch the new mount's read twice.
    expect(
      request.mock.calls.filter(([path]) => isActiveGroup(path)).length,
    ).toBeGreaterThan(before);
    expect(host.textContent).toContain('No bookings in this group.');
    expect(host.textContent).not.toContain('Synthetic hotel');
  },
);

test('a continuation started during notice debounce cannot save the previous snapshot', async () => {
  vi.useFakeTimers();
  history.replaceState(null, '', '/trips');
  let fresh = false;
  const activeRead = (path: string) =>
    path.startsWith('/api/bookings?') &&
    path.includes('group=PENDING_AND_ACTIVE');
  request.mockImplementation(async (path) => {
    if (activeRead(path) && !fresh) {
      if (path.includes('cursor=')) {
        return Response.json({ items: [], nextCursor: null });
      }
      return Response.json({ items: [original], nextCursor: 'old-cursor' });
    }
    if (path.startsWith('/api/bookings?'))
      return Response.json({ items: [], nextCursor: null });
    return new Response(null, { status: 503 });
  });
  await render();
  invalidate!();
  await click('Load more');
  expect(request.mock.calls.some(([path]) => path.includes('old-cursor'))).toBe(
    true,
  );
  await click('Not reviewed');
  fresh = true;
  const before = request.mock.calls.filter(([path]) => activeRead(path)).length;
  await click('Pending and active');
  expect(
    request.mock.calls.filter(([path]) => activeRead(path)).length,
  ).toBeGreaterThan(before);
  expect(host.textContent).not.toContain('Synthetic hotel');
});
