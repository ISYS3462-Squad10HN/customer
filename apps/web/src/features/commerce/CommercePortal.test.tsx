// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { CommercePortal } from './CommercePortal';
import { navigate } from '../../app/navigation';
import { portalSession } from '../sign-in/session';

const stay = {
  providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73071',
  roomId: '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9',
  cityCode: 'JP-TYO',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-15',
  roomQuantity: 1,
  adults: 2,
  children: 0,
};
const checkout =
  '/checkout?' +
  new URLSearchParams(
    Object.entries(stay).map(([name, value]) => [name, String(value)]),
  );
const quoteId = '019af234-5000-7000-8d00-000000000001';
const bookingId = '019af234-5100-7000-8d00-000000000001';
const paymentId = '019af234-5100-7000-8d00-000000000002';
const premiumPayment = {
  paymentId,
  purpose: 'PREMIUM',
  currency: 'USD',
  amountMinor: 10000,
  amountUsd: 100,
  status: 'REQUIRES_ACTION',
  cardAttemptPending: false,
};
const order = '/trips/' + bookingId;
const partnerFixture = {
  ...stay,
  quoteId,
  currency: 'USD',
  amountMinor: 5500,
  expiresAt: '2026-12-14T03:10:00Z',
  orderId: bookingId,
  paymentSessionId: paymentId,
  pmsBookingId: 'demo-relay',
  cancellationPolicy: 'Full refund before check-in.',
  status: 'QUOTED',
  paymentStatus: 'UNPAID',
  fundsVersion: 0,
};
// Identity's sign-in reply (fixture only). The form below decides who signs in next.
let nextCustomer = 'guest-b';
const identityReply = () => ({
  accessToken: 'token-' + nextCustomer,
  tokenType: 'Bearer',
  expiresInSeconds: 3600,
  customer: { customerId: nextCustomer, role: 'CUSTOMER', email: null },
});
const signInAs = (customerId: string) =>
  portalSession.signIn({
    accessToken: 'token-' + customerId,
    expiresInSeconds: 3600,
    customerId,
    role: 'CUSTOMER',
  });
const quote = {
  quoteId,
  amountMinor: 25950,
  discountAmountMinor: 1000,
  currency: 'USD',
  expiresAt: '2026-12-14T03:10:00Z',
};
const receipt = {
  bookingId,
  paymentId,
  status: 'RECONCILING_DISPATCH',
  paymentStatus: 'CAPTURED',
};
const booking = {
  ...stay,
  ...receipt,
  roomName: 'Tokyo Double',
  currency: 'USD',
  amountMinor: 25950,
  status: 'PENDING_APPROVAL',
};
const standard = {
  tier: 'STANDARD',
  status: 'ACTIVE',
  startedAt: null,
  validUntil: null,
};
const premium = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: '2026-12-14T03:00:00Z',
  validUntil: '2027-12-14T03:00:00Z',
};
const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
const request = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();
const json = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), {
    status,
    headers: { 'content-type': 'application/json' },
  });
const calls = (path: string) =>
  request.mock.calls
    .filter(([url]) => url === '/api/' + path)
    .map(([, init]) => init);
function button(text: string) {
  const el = Array.from(host.querySelectorAll('button')).find((b) =>
    b.textContent?.trim().startsWith(text),
  );
  if (!el) throw new Error(text + ' not found in ' + host.textContent);
  return el;
}
const click = (text: string) =>
  act(async () => {
    button(text).click();
  });
const accept = () =>
  act(async () => {
    host.querySelector<HTMLInputElement>('[type=checkbox]')!.click();
  });
/** Signs in through main's real sign-in form, as Identity would answer. */
async function signInThroughForm(customerId: string) {
  nextCustomer = customerId;
  const form = host.querySelector('form')!;
  const field = (name: string) =>
    form.elements.namedItem(name) as HTMLInputElement;
  field('email').value = 'synthetic_user@example.com';
  field('password').value = 'Synthetic1!';
  await act(async () => form.requestSubmit());
}
/** Signs out from Account, where main's portal offers it. */
const signOutOf = async () => {
  await act(async () => navigate('/account'));
  await click('Sign out');
};
async function advanceCheckout() {
  await click('Continue to guests');
  await click('Confirm guests and continue');
}

const mount = async (path: string, advance = true) => {
  history.replaceState(null, '', path);
  await act(async () =>
    root.render(
      <CommercePortal pages={{ favourites: () => <h1>Saved events</h1> }} />,
    ),
  );
  if (advance && host.querySelector('#checkout-stay:not([hidden])')) {
    await advanceCheckout();
  }
};
beforeEach(() => {
  document.body.append(host);
  root = createRoot(host);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-12-14T03:00:00Z'));
  vi.stubGlobal('fetch', async (url: string, init: RequestInit) =>
    url === '/api/demo/partner/link'
      ? json({ mode: 'SIMULATED' })
      : request(url, init),
  );
  signInAs('guest-a');
  nextCustomer = 'guest-b';
  request.mockReset().mockImplementation(async (url) => {
    if (url === '/api/auth/sessions') return json(identityReply());
    if (url === '/api/auth/sessions/current')
      return new Response(null, { status: 204 });
    if (url === '/api/payments/config') return json({ publishableKey: null });
    if (url === '/api/booking-quotes') return json(quote);
    if (url === '/api/bookings') return json(receipt, 202);
    if (url.startsWith('/api/bookings?'))
      return json({ items: [booking], nextCursor: null });
    if (url === '/api/bookings/' + bookingId) return json(booking);
    if (url.startsWith('/api/providers/'))
      return json({
        roomId: stay.roomId,
        roomName: 'Double',
        roomType: 'DOUBLE_BED',
        stockBasis: 'STAY_AVAILABILITY',
        amenities: [],
        pricePerNight: 95,
        availableQuantity: 3,
      });
    if (url === '/api/memberships/me') return json(standard);
    if (url === '/api/payments/' + paymentId) return json(premiumPayment);
    if (url === '/api/memberships/premium/checkout')
      return json(
        { paymentId, status: 'REQUIRES_ACTION', amountUsd: 100 },
        201,
      );
    return json({ message: 'Unexpected request' }, 503);
  });
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  portalSession.signOut();
  sessionStorage.clear();
  localStorage.clear();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  vi.restoreAllMocks();
});

test('Trips only shows the matching booking payment and refund', async () => {
  const base = request.getMockImplementation()!;
  const refunded = {
    ...booking,
    status: 'REJECTED',
    paymentStatus: 'REFUNDED',
  };
  let matching = false;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/bookings/' + bookingId) return json(refunded);
    if (url === '/api/payments/' + paymentId)
      return json({
        ...refunded,
        purpose: 'BOOKING',
        status: 'REFUNDED',
        bookingId: matching ? bookingId : quoteId,
        capturedAt: '2026-12-14T03:00:00Z',
        refundedAt: '2026-12-14T03:01:00Z',
        refundedAmountMinor: refunded.amountMinor,
      });
    return base(url, init);
  });
  await mount(order);
  await click('View payment details');
  expect(host.textContent).toContain('Payment details do not match');
  expect(host.textContent).not.toContain('Amount refunded');
  matching = true;
  await click('View payment details');
  const details = host.querySelector('[aria-label="Payment details"]')!;
  expect(details.textContent).toContain(paymentId);
  expect(details.textContent?.match(/259\.50/g)).toHaveLength(2);
  await click('Hide payment details');
  expect(host.textContent).not.toContain('Amount refunded');
});

test('Payment details separate the hold, the hotel transfer and the bank payout', async () => {
  const base = request.getMockImplementation()!;
  let payment: Record<string, string> = {};
  request.mockImplementation(async (url, init) => {
    const current = {
      ...booking,
      paymentStatus:
        payment.status === 'AUTHORIZED' ? 'PROCESSING' : payment.status,
    };
    if (url === '/api/bookings/' + bookingId) return json(current);
    if (url === '/api/payments/' + paymentId)
      return json({
        ...current,
        purpose: 'BOOKING',
        refundedAmountMinor: 0,
        ...payment,
      });
    return base(url, init);
  });
  const details = async (next: Record<string, string>) => {
    payment = next;
    act(() => root.unmount());
    root = createRoot(host);
    await mount(order);
    await click('View payment details');
    return host.querySelector('[aria-label="Payment details"]')!.textContent;
  };
  const authorizedAt = '2026-12-14T03:00:00Z';
  const releasedAt = '2026-12-14T03:05:00Z';
  const paidOutAt = '2026-12-20T03:00:00Z';

  const held = await details({ status: 'AUTHORIZED', authorizedAt });
  expect(held).toContain('Held on');
  expect(held).not.toContain('Captured on');

  const captured = await details({ status: 'CAPTURED', authorizedAt });
  expect(captured).toContain('Held on');
  expect(captured).not.toContain('Bank payout');

  const released = await details({ status: 'RELEASED', releasedAt });
  expect(released).toContain('Bank payout (test mode)Not paid yet');

  const paidOut = await details({ status: 'PAID_OUT', releasedAt, paidOutAt });
  expect(paidOut).toContain(new Date(paidOutAt).toLocaleString());
  expect(paidOut).not.toContain('Not paid yet');
});

test('Hanoi checkout recovers a lost reply and shows owner refund separately from the booking', async () => {
  let current = { ...partnerFixture };
  const actions: string[] = [];
  request.mockImplementation(async (url, init) => {
    if (url === '/api/demo/partner')
      return init.method === 'POST' ? json(current) : json([current]);
    if (url !== '/api/demo/partner/' + bookingId)
      throw new Error('Unexpected CP payment');
    if (init.method === 'POST') {
      const event = JSON.parse(String(init.body));
      expect(event.paymentSessionId).toBe(paymentId);
      expect(event.quoteId).toBe(quoteId);
      actions.push(event.action);
      const next: Record<string, string[]> = {
        LOST_REPLY: ['OUTCOME_UNKNOWN', 'PAID'],
        CREATE_RESOLVED: ['PENDING_APPROVAL', 'PAID'],
        BOOKING_CONFIRMED: ['CONFIRMED', 'PAID'],
        CANCEL: ['CANCELLED', 'REFUND_PENDING'],
        REFUNDED: ['CANCELLED', 'REFUNDED'],
      };
      const [status, paymentStatus] = next[event.action]!;
      current = { ...current, status: status!, paymentStatus: paymentStatus! };
    }
    return json(current);
  });
  await mount('/checkout?partner=hanoi');
  await act(async () => {
    host
      .querySelector('form')!
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  });
  const submitted = JSON.parse(String(calls('demo/partner')[0]?.body));
  expect(submitted.stay.cityCode).toBe('VN-HAN');
  expect(location.search).toBe('?partner=' + bookingId);
  expect(button('Simulate payment').getAttribute('aria-disabled')).toBe('true');
  await accept();
  await act(async () => {
    host.querySelectorAll<HTMLInputElement>('input[type=checkbox]')[1]!.click();
  });
  await click('Simulate payment');
  expect(host.textContent).toContain('Do not pay again');
  await click('Refresh status');
  await click('Simulate booking reply');
  await click('Simulate owner confirmation');
  await click('Cancel stay');
  await click('Keep stay');
  await click('Cancel stay');
  await click('Confirm cancellation');
  expect(host.textContent).toContain('Owner refund pending');
  await click('Simulate owner refund');
  expect(actions).toEqual([
    'LOST_REPLY',
    'CREATE_RESOLVED',
    'BOOKING_CONFIRMED',
    'CANCEL',
    'REFUNDED',
  ]);
  await act(async () => navigate('/trips?partner=all'));
  expect(host.textContent).toContain('Cancelled · Refunded by owner');
  expect(calls('bookings')).toHaveLength(0);
});

test('a lost Hanoi quote keeps the same request key on reload and clears it on success', async () => {
  let lost = true;
  request.mockImplementation(async (_url, init) => {
    if (init.method === 'POST' && lost) {
      lost = false;
      throw new TypeError('Reply lost');
    }
    return json(partnerFixture);
  });
  const submit = () =>
    act(async () => {
      host
        .querySelector('form')!
        .dispatchEvent(
          new Event('submit', { bubbles: true, cancelable: true }),
        );
    });
  await mount('/checkout?partner=hanoi');
  await submit();
  expect(host.querySelector('[role=alert]')?.textContent).toContain(
    'Connection interrupted',
  );
  act(() => root.unmount());
  root = createRoot(host);
  await mount('/checkout?partner=hanoi');
  await submit();
  const [first, retry] = calls('demo/partner');
  expect(retry!.body).toEqual(first!.body);
  expect(retry!.headers).toEqual(first!.headers);
  expect(location.search).toBe('?partner=' + bookingId);
  await act(async () => navigate('/checkout?partner=hanoi'));
  await submit();
  expect(calls('demo/partner')[2]!.headers).not.toEqual(first!.headers);
});

test('the simulated partner still accepts a stay over 30 nights', async () => {
  request.mockImplementation(async () => json(partnerFixture));
  await mount('/checkout?partner=hanoi');
  const form = host.querySelector('form')!;
  const night = (offset: number) =>
    new Date(Date.now() + offset * 86_400_000).toISOString().slice(0, 10);
  await act(async () => {
    const checkOut = form.elements.namedItem('checkOut') as HTMLInputElement;
    checkOut.value = night(45);
    form.requestSubmit();
  });
  expect(calls('demo/partner')).toHaveLength(1);
});

test('a paid partner quote never offers a second payment', async () => {
  request.mockImplementation(async () =>
    json({ ...partnerFixture, paymentStatus: 'PAID' }),
  );
  await mount('/trips?partner=' + bookingId);
  expect(host.querySelector('[role=alert]')?.textContent).toContain(
    'Check Trips',
  );
  expect(host.textContent).not.toContain('Simulate payment');
});

test('partner quotes expire, require new acceptance and reject malformed owner totals', async () => {
  const next = '019af234-5100-7000-8d00-000000000099';
  request.mockImplementation(async (url, init) => {
    if (url === '/api/demo/partner' && init.method === 'POST') {
      expect(JSON.parse(String(init.body)).replacesOrderId).toEqual(bookingId);
      return json({ ...partnerFixture, orderId: next });
    }
    if (url.endsWith(next))
      return json({ ...partnerFixture, orderId: next, amountMinor: -1 });
    return json(partnerFixture);
  });
  await mount('/trips?partner=' + bookingId);
  await accept();
  await act(async () => {
    vi.advanceTimersByTime(600000);
  });
  expect(host.textContent).toContain('Quote expired');
  await click('Replace quote');
  expect(host.textContent).toContain('could not be verified');
  expect(host.textContent).not.toContain('Simulate payment');
});

test('a signed-out stay returns through the shell and only its explicitly accepted replacement can be charged', async () => {
  portalSession.signOut();
  await mount('/sign-in?returnTo=' + encodeURIComponent(checkout));
  await signInThroughForm('guest-a');
  expect(location.pathname).toBe('/checkout');
  await advanceCheckout();
  expect(JSON.parse(calls('booking-quotes')[0]!.body as string)).toEqual(stay);
  expect(host.textContent).toMatch(/USD\s259.50/);
  await click('Pay');
  expect(calls('bookings')).toHaveLength(0);
  await accept();
  const replacement = crypto.randomUUID();
  request.mockResolvedValueOnce(
    json({ ...quote, quoteId: replacement, amountMinor: 27450 }),
  );
  // Browsers drop focus from the checkbox when it is disabled; jsdom does not.
  (document.activeElement as HTMLElement).blur();
  await click('Simulate price change');
  expect(JSON.parse(calls('booking-quotes')[1]!.body as string).refreshOf).toBe(
    quoteId,
  );
  expect(document.activeElement?.textContent).toBe('Review the new total');
  expect(host.textContent).toMatch(/USD\s274.50/);
  expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
  await accept();
  await act(async () => {
    const pay = button('Pay');
    pay.click();
    pay.click();
  });
  expect(calls('bookings')).toHaveLength(1);
  expect(JSON.parse(calls('bookings')[0]!.body as string).acceptedQuoteId).toBe(
    replacement,
  );
  expect(location.pathname).toBe(order);
  expect(host.textContent).toContain(bookingId);
  expect(host.textContent).toContain('Captured');
  expect(host.textContent).toContain('Awaiting provider approval');
});

test.each([false, true])(
  'the replacement total matches Pay immediately and still requires acceptance (reduced motion: %s)',
  async (reducedMotion) => {
    vi.stubGlobal('matchMedia', () => ({ matches: reducedMotion }));
    await mount(checkout);
    await accept();
    const replacement = crypto.randomUUID();
    request.mockResolvedValueOnce(
      json({ ...quote, quoteId: replacement, amountMinor: 27450 }),
    );
    await click('Simulate price change');

    // Do not advance timers: no in-between amount should appear after repricing.
    const summaryTotal = host.querySelector('.checkout-price dd.rs-digits')!;
    const visibleTotal =
      summaryTotal.querySelector('[aria-hidden="true"]')?.textContent ??
      summaryTotal.textContent;
    const stickyTotal = host.querySelector('.checkout-submit strong')!;
    expect(visibleTotal).toMatch(/^USD\s274\.50$/);
    expect(visibleTotal).toBe(stickyTotal.textContent);
    expect(button('Pay').textContent).toBe('Pay ' + visibleTotal);
    expect(
      host.querySelector<HTMLInputElement>('[type=checkbox]')?.checked,
    ).toBe(false);
    expect(button('Pay').getAttribute('aria-disabled')).toBe('true');

    await click('Pay');
    expect(calls('bookings')).toHaveLength(0);
    await accept();
    await act(async () => {
      const pay = button('Pay');
      pay.click();
      pay.click();
    });
    expect(calls('bookings')).toHaveLength(1);
    expect(JSON.parse(String(calls('bookings')[0]!.body)).acceptedQuoteId).toBe(
      replacement,
    );
  },
);

test.each(['same-page retry', 'reload'])(
  'a lost quote refresh replays the exact request on %s and requires new acceptance',
  async (recovery) => {
    const base = request.getMockImplementation()!;
    const replacement = {
      ...quote,
      quoteId: crypto.randomUUID(),
      amountMinor: 27450,
    };
    let originalRefresh: RequestInit | undefined;
    request.mockImplementation(async (url, init) => {
      if (url !== '/api/booking-quotes') return base(url, init);
      const { refreshOf } = JSON.parse(String(init.body));
      if (!refreshOf) return json(quote);
      if (!originalRefresh) {
        originalRefresh = init;
        throw new TypeError('Lost reply after superseding the quote');
      }
      if (
        init.body !== originalRefresh.body ||
        new Headers(init.headers).get('Idempotency-Key') !==
          new Headers(originalRefresh.headers).get('Idempotency-Key') ||
        new Headers(init.headers).get('X-Demo-Reprice') !==
          new Headers(originalRefresh.headers).get('X-Demo-Reprice')
      )
        return json({ code: 'PRICE_CHANGED' }, 409);
      return json(replacement);
    });

    await mount(checkout);
    await accept();
    await click('Simulate price change');
    const refresh = calls('booking-quotes')[1]!;
    expect(JSON.parse(String(refresh.body))).toEqual({
      ...stay,
      refreshOf: quoteId,
    });
    expect(new Headers(refresh.headers).get('X-Demo-Reprice')).toBe('true');
    expect(new Headers(refresh.headers).get('Idempotency-Key')).toBeTruthy();
    expect(host.textContent).toContain('Connection interrupted');
    expect(button('Refresh quote').closest('.checkout-payment')).not.toBeNull();
    expect(
      host.querySelector<HTMLInputElement>('[type=checkbox]')?.disabled,
    ).toBe(true);
    await accept();
    await click('Pay');
    expect(calls('bookings')).toHaveLength(0);

    if (recovery === 'reload') {
      act(() => root.unmount());
      root = createRoot(host);
      await mount(checkout);
    } else {
      await click('Refresh quote');
      expect(document.activeElement?.textContent).toBe('Review the new total');
    }
    expect(calls('booking-quotes')).toHaveLength(3);
    expect(sessionStorage.length).toBe(0);
    expect(host.textContent).toMatch(/USD\s274.50/);
    expect(
      host.querySelector<HTMLInputElement>('[type=checkbox]')?.checked,
    ).toBe(false);
    await click('Pay');
    expect(calls('bookings')).toHaveLength(0);

    await accept();
    await click('Pay');
    expect(calls('bookings')).toHaveLength(1);
    expect(JSON.parse(String(calls('bookings')[0]!.body)).acceptedQuoteId).toBe(
      replacement.quoteId,
    );
  },
);

test('a dropped 202 recovers the same booking even if Discovery is down on reload', async () => {
  const base = request.getMockImplementation()!;
  let acceptedQuoteId: string | undefined;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/bookings') {
      acceptedQuoteId = JSON.parse(String(init.body)).acceptedQuoteId;
      // The fixture commits checkout; the accepted response body never reaches the client.
      return new Response(
        new ReadableStream({
          start(controller) {
            controller.error(new Error('Dropped 202 body'));
          },
        }),
        { status: 202 },
      );
    }
    if (url === '/api/demo/recover?quoteId=' + acceptedQuoteId)
      return json(receipt);
    return base(url, init);
  });

  await mount(checkout);
  await accept();
  await click('Pay');
  expect(acceptedQuoteId).toBe(quoteId);
  expect(host.textContent).toContain('Payment may still be processing');
  expect(host.textContent).not.toContain('Your order');
  expect(host.querySelector('select')).toBeNull();
  expect(host.querySelector('#checkout-guests')?.textContent).toMatch(
    /Adults2/,
  );
  expect(Object.values(sessionStorage)).toEqual([quoteId]);

  act(() => root.unmount());
  root = createRoot(host);
  const original = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url.startsWith('/api/providers/') ? json({}, 503) : original(url, init),
  );
  await mount(checkout + '&branchId=01a1f640-bc00-7aaa-8aaa-0c2ace5710e9');
  expect(host.textContent).not.toContain('Nothing has been charged');
  expect(calls('demo/recover?quoteId=' + quoteId)).toHaveLength(1);
  const recovered = host.querySelector<HTMLAnchorElement>(
    'a[href="' + order + '"]',
  );
  expect(recovered?.textContent).toBe('View order status');
  // jsdom does not follow native links across pages.
  await act(async () => navigate(recovered!.getAttribute('href')!));
  expect(location.pathname).toBe(order);
  expect(host.textContent).toContain('Captured');
  expect(host.textContent).toContain('Awaiting provider approval');
  expect(calls('bookings')).toHaveLength(1);
  expect(calls('booking-quotes')).toHaveLength(1);
});

test('a lost payment response only recovers the original order, including after reload', async () => {
  await mount(checkout);
  await accept();
  request.mockRejectedValueOnce(new Error('lost response'));
  await click('Pay');
  expect(host.textContent).toContain('Payment may still be processing');
  expect(JSON.stringify(sessionStorage)).not.toContain('demo_success');
  request.mockResolvedValueOnce(json(receipt));
  await click('Recover original order');
  expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
  await act(async () => navigate('/trips'));
  expect(host.textContent).toContain('Tokyo Double');
  request.mockImplementation(async (url) =>
    url.startsWith('/api/demo/recover') ? json(receipt) : json({}, 503),
  );
  await act(async () => navigate(checkout));
  expect(calls('demo/recover?quoteId=' + quoteId)).toHaveLength(2);
  expect(calls('bookings')).toHaveLength(1);
  expect(calls('booking-quotes')).toHaveLength(1);
});

test('recovering a lost payment keeps keyboard focus on the order step', async () => {
  await mount(checkout);
  await accept();
  button('Pay').focus();
  request.mockRejectedValueOnce(new Error('lost response'));
  await click('Pay');
  expect(document.activeElement?.textContent).toBe('Checking your payment');
  button('Recover original order').focus();
  request.mockResolvedValueOnce(json(receipt));
  await click('Recover original order');
  expect(document.activeElement?.textContent).toBe('Your order');
});

test('a lost payment reply does not take focus from another control', async () => {
  await mount(checkout);
  await accept();
  button('Pay').focus();
  let loseReply!: (cause: Error) => void;
  request.mockImplementationOnce(
    () => new Promise((_, reject) => (loseReply = reject)),
  );
  await click('Pay');
  const trips = host.querySelector<HTMLAnchorElement>('a[href="/trips"]')!;
  trips.focus();
  await act(async () => loseReply(new Error('lost response')));
  expect(host.textContent).toContain('Payment may still be processing');
  expect(document.activeElement).toBe(trips);
});

test.each([
  ['QUOTE_EXPIRED', 409],
  ['PRICE_CHANGED', 409],
])(
  'a payment refused with %s keeps focus in the payment step',
  async (code, status) => {
    await mount(checkout);
    await accept();
    button('Pay').focus();
    request.mockResolvedValueOnce(json({ code }, status));
    await click('Pay');
    expect(document.activeElement?.textContent).toBe('Payment');
    button('Refresh quote').focus();
    await click('Refresh quote');
    expect(document.activeElement?.textContent).toBe('Price summary');
  },
);

test('a quote that expires moves focus only when it removes the focused control', async () => {
  const minutes = 10 * 60 * 1000;
  await mount(checkout);
  const timer = host.querySelector('[role="timer"]');
  expect(timer?.querySelector('[aria-hidden="true"]')?.textContent).toBe(
    '10:00',
  );
  await act(async () => vi.advanceTimersByTime(1500));
  expect(timer?.querySelector('[aria-hidden="true"]')?.textContent).toBe(
    '9:59',
  );
  host.querySelector<HTMLInputElement>('[type=checkbox]')!.focus();
  await act(async () => vi.advanceTimersByTime(minutes - 1500));
  expect(host.textContent).toContain('This quote expired.');
  expect(host.querySelector('[role="timer"]')).toBeNull();
  expect(document.activeElement?.textContent).toBe('Payment');

  act(() => root.unmount());
  root = createRoot(host);
  vi.setSystemTime(new Date('2026-12-14T03:00:00Z'));
  await mount(checkout);
  const trips = host.querySelector<HTMLAnchorElement>('a[href="/trips"]')!;
  trips.focus();
  await act(async () => vi.advanceTimersByTime(minutes));
  expect(host.textContent).toContain('This quote expired.');
  expect(document.activeElement).toBe(trips);
});

test('a refreshed quote does not take focus from another control', async () => {
  await mount(checkout);
  button('Refresh quote').focus();
  let answer!: (reply: Response) => void;
  request.mockImplementationOnce(
    () => new Promise((resolve) => (answer = resolve)),
  );
  await click('Refresh quote');
  const trips = host.querySelector<HTMLAnchorElement>('a[href="/trips"]')!;
  trips.focus();
  await act(async () =>
    answer(json({ ...quote, quoteId: crypto.randomUUID() })),
  );
  expect(host.textContent).toContain('Price summary');
  expect(host.textContent).not.toContain('Previous total');
  expect(document.activeElement).toBe(trips);
});

test('refresh sends nothing while offline', async () => {
  await mount(checkout);
  vi.spyOn(window.navigator, 'onLine', 'get').mockReturnValue(false);
  await act(async () => window.dispatchEvent(new Event('offline')));
  await click('Refresh quote');
  expect(calls('booking-quotes')).toHaveLength(1);
  await act(async () => vi.advanceTimersByTime(600_000));
  expect(host.textContent).toContain('Reconnect to refresh your quote.');
  await click('Refresh quote');
  expect(calls('booking-quotes')).toHaveLength(1);
});

test('a failed quote refresh keeps focus in the payment step', async () => {
  await mount(checkout);
  button('Refresh quote').focus();
  request.mockRejectedValueOnce(new Error('unavailable'));
  await click('Refresh quote');
  expect(host.textContent).toContain('Refresh to verify the latest price');
  expect(document.activeElement?.textContent).toBe('Payment');

  let fail!: (cause: Error) => void;
  request.mockImplementationOnce(
    () => new Promise((_, reject) => (fail = reject)),
  );
  const refresh = button('Refresh quote');
  refresh.focus();
  await click('Refresh quote');
  // Browsers drop focus from a disabled button, so it stays enabled and ignores presses.
  expect(refresh.disabled).toBe(false);
  expect(refresh.getAttribute('aria-disabled')).toBe('true');
  const attempts = calls('booking-quotes').length;
  await click('Refresh quote');
  expect(calls('booking-quotes')).toHaveLength(attempts);
  await act(async () => fail(new Error('unavailable')));
  expect(document.activeElement).toBe(refresh);
});

test('recovery keeps focus on its button while offline or failing, then follows the order after reconnecting', async () => {
  await mount(checkout);
  await accept();
  request.mockRejectedValueOnce(new Error('lost response'));
  await click('Pay');
  act(() => root.unmount());
  root = createRoot(host);
  const original = request.getMockImplementation()!;
  let found = false;
  request.mockImplementation(async (url, init) =>
    url.startsWith('/api/demo/recover')
      ? found
        ? json(receipt)
        : json({ message: 'Unavailable' }, 503)
      : original(url, init),
  );
  await mount(checkout);
  const recover = button('Recover original order');
  recover.focus();
  await click('Recover original order');
  expect(document.activeElement).toBe(recover);

  const onLine = vi
    .spyOn(window.navigator, 'onLine', 'get')
    .mockReturnValue(false);
  await act(async () => window.dispatchEvent(new Event('offline')));
  expect(recover.disabled).toBe(false);
  expect(recover.getAttribute('aria-disabled')).toBe('true');
  const attempts = calls('demo/recover?quoteId=' + quoteId).length;
  await click('Recover original order');
  expect(calls('demo/recover?quoteId=' + quoteId)).toHaveLength(attempts);
  expect(document.activeElement).toBe(recover);

  found = true;
  onLine.mockReturnValue(true);
  await act(async () => window.dispatchEvent(new Event('online')));
  expect(document.activeElement?.textContent).toBe('Your order');
});

test('an order found while the page loads does not take focus', async () => {
  await mount(checkout);
  await accept();
  request.mockRejectedValueOnce(new Error('lost response'));
  await click('Pay');
  act(() => root.unmount());
  root = createRoot(host);
  const original = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url.startsWith('/api/demo/recover') ? json(receipt) : original(url, init),
  );
  await mount(checkout);
  expect(host.textContent).toContain('Your order');
  expect(document.activeElement).toBe(document.body);
});

test('refresh recovers a checkout already claimed in another tab', async () => {
  await mount(checkout);
  request
    .mockResolvedValueOnce(json({ code: 'CHECKOUT_IN_PROGRESS' }, 409))
    .mockResolvedValueOnce(json(receipt));
  await click('Refresh quote');
  expect(calls('demo/recover?quoteId=' + quoteId)).toHaveLength(1);
  expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
  expect(calls('bookings')).toHaveLength(0);
  expect(Object.values(sessionStorage)).toEqual([quoteId]);
});

test('a concurrent claim takes the customer out of an open editor and back to the original order', async () => {
  await mount(checkout);
  let reply!: (response: Response) => void;
  request
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          reply = resolve;
        }),
    )
    .mockResolvedValueOnce(json(receipt));
  await click('Refresh quote');
  await act(async () =>
    host
      .querySelector<HTMLButtonElement>(
        'button[aria-controls="checkout-guests"]',
      )!
      .click(),
  );
  checkoutDialog('#checkout-guests dialog');
  await click('Edit guests and rooms');
  expect(host.querySelector('dialog[open]')).not.toBeNull();
  await act(async () => reply(json({ code: 'CHECKOUT_IN_PROGRESS' }, 409)));
  expect(host.querySelector('dialog[open]')).toBeNull();
  expect(
    host
      .querySelector('#checkout-payment:not([hidden]) a')
      ?.getAttribute('href'),
  ).toBe(order);
  expect(
    host.querySelector('#checkout-payment')?.contains(document.activeElement),
  ).toBe(true);
  expect(calls('demo/recover?quoteId=' + quoteId)).toHaveLength(1);
  expect(calls('bookings')).toHaveLength(0);
});

test('a pending 202 opens the original payment in Trips without resubmission', async () => {
  const pending = {
    ...booking,
    status: 'RECONCILING_PAYMENT',
    paymentStatus: 'PROCESSING',
  };
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/bookings') return json(pending, 202);
    if (url === '/api/bookings/' + bookingId) return json(pending);
    return base(url, init);
  });
  await mount(checkout);
  await accept();
  await click('Pay');
  expect(location.pathname).toBe(order);
  const link = host.querySelector<HTMLAnchorElement>(
    'a[href="/checkout?reconcile=' + bookingId + '"]',
  );
  expect(link?.textContent).toBe('Check payment in Checkout');
  await act(async () => link!.click());
  expect(button('Confirm test payment')).toBeTruthy();
  expect(calls('bookings')).toHaveLength(1);
});

test('only a verified unsent expiry releases recovery for a fresh quote', async () => {
  await mount(checkout);
  await accept();
  request.mockRejectedValueOnce(new Error('connection lost'));
  await click('Pay');
  request.mockResolvedValueOnce(json({ code: 'PAYMENT_MISMATCH' }, 409));
  await click('Recover original order');
  expect(calls('booking-quotes')).toHaveLength(1);
  request
    .mockResolvedValueOnce(json({ code: 'QUOTE_EXPIRED' }, 409))
    .mockResolvedValueOnce(json({ ...quote, quoteId: crypto.randomUUID() }));
  await click('Recover original order');
  expect(calls('booking-quotes')).toHaveLength(2);
  expect(JSON.parse(String(calls('booking-quotes')[1]!.body)).refreshOf).toBe(
    quoteId,
  );
  expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
  expect(calls('bookings')).toHaveLength(1);
});

test('a missing attempt refreshes the same intent; a late claim keeps payment locked', async () => {
  await mount(checkout);
  await accept();
  request.mockRejectedValueOnce(new Error('connection lost'));
  await click('Pay');
  request
    .mockResolvedValueOnce(json({ code: 'NOT_FOUND' }, 404))
    .mockResolvedValueOnce(json({ code: 'CHECKOUT_IN_PROGRESS' }, 409));
  await click('Recover original order');
  expect(JSON.parse(calls('booking-quotes')[1]!.body as string).refreshOf).toBe(
    quoteId,
  );
  expect(host.textContent).toContain('Payment may still be processing');
  request.mockResolvedValueOnce(json(receipt));
  await click('Recover original order');
  expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
  expect(calls('bookings')).toHaveLength(1);
});

test.each([
  new Response(null, { status: 404 }),
  json({ code: 'QUOTE_NOT_FOUND' }, 404),
])(
  'a demo recovery with an unverified missing attempt stays locked',
  async (response) => {
    await mount(checkout);
    await accept();
    request.mockRejectedValueOnce(new Error('connection lost'));
    await click('Pay');
    request.mockResolvedValueOnce(response);
    await click('Recover original order');
    expect(host.textContent).toContain('Recover original order');
    expect(calls('booking-quotes')).toHaveLength(1);
    expect(calls('bookings')).toHaveLength(1);
  },
);

test.each([
  new Response(null, { status: 402 }),
  new Response(null, { status: 404 }),
  json({ code: 'QUOTE_NOT_FOUND' }, 404),
])('an unverified demo payment refusal stays locked', async (response) => {
  await mount(checkout);
  await accept();
  request.mockResolvedValueOnce(response);
  await click('Pay');

  expect(host.textContent).toContain('Recover original order');
  expect(host.textContent).not.toContain('Refresh quote');
  expect(calls('booking-quotes')).toHaveLength(1);
  expect(calls('bookings')).toHaveLength(1);
});

test('an unsuccessful request before claim can recover with a new explicit acceptance', async () => {
  await mount(checkout);
  await accept();
  request.mockRejectedValueOnce(new Error('connection lost'));
  await click('Pay');
  request
    .mockResolvedValueOnce(json({ code: 'NOT_FOUND' }, 404))
    .mockResolvedValueOnce(json({ ...quote, quoteId: crypto.randomUUID() }));
  await click('Recover original order');
  expect(JSON.parse(calls('booking-quotes')[1]!.body as string).refreshOf).toBe(
    quoteId,
  );
  expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
  expect(sessionStorage.length).toBe(0);
  expect(calls('bookings')).toHaveLength(1);
});

test('an expired quote clears acceptance, and a verified decline can be reviewed and retried', async () => {
  await mount(checkout);
  await accept();
  await act(async () => vi.advanceTimersByTimeAsync(600000));
  expect(host.textContent).toContain('expired');
  expect(host.querySelector('[type=checkbox]')).toBeNull();
  expect(button('Refresh quote').closest('.checkout-payment')).not.toBeNull();
  request.mockResolvedValueOnce(
    json({
      ...quote,
      quoteId: crypto.randomUUID(),
      amountMinor: 165000,
      currency: 'KRW',
      expiresAt: '2026-12-14T03:20:00Z',
    }),
  );
  await click('Refresh quote');
  expect(host.textContent).toMatch(/KRW\s165,000/);
  await accept();
  const select = host.querySelector('select')!;
  act(() => {
    select.value = 'demo_decline';
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
  request.mockResolvedValueOnce(
    json(
      { code: 'PAYMENT_DECLINED', message: 'Declined by test processor' },
      402,
    ),
  );
  await click('Pay');
  expect(host.textContent).toContain('Declined by test processor');
  expect(host.querySelector('.checkout-demo summary')?.textContent).toContain(
    'Declined',
  );
  expect(sessionStorage.length).toBe(0);
  expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
});

test('a verified decline and retry on the same quote show only the paid stay after reload', async () => {
  const base = request.getMockImplementation()!;
  let paid = false;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/bookings') {
      const body = JSON.parse(String(init.body));
      if (body.paymentMethodToken === 'demo_decline')
        return json(
          { code: 'PAYMENT_DECLINED', message: 'Card declined' },
          402,
        );
      paid = true;
      return json(receipt, 202);
    }
    if (url.startsWith('/api/bookings?'))
      return json({ items: paid ? [booking] : [], nextCursor: null });
    return base(url, init);
  });
  await mount(checkout);
  const select = host.querySelector('select')!;
  act(() => {
    select.value = 'demo_decline';
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await accept();
  await click('Pay');
  expect(host.textContent).toContain('Card declined');
  expect(sessionStorage.length).toBe(0);
  act(() => {
    select.value = 'demo_success';
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await accept();
  await click('Pay');
  expect(location.pathname).toBe(order);
  const attempts = calls('bookings');
  expect(attempts).toHaveLength(2);
  expect(
    attempts.map((attempt) => JSON.parse(String(attempt.body)).acceptedQuoteId),
  ).toEqual([quoteId, quoteId]);
  expect(new Headers(attempts[0]!.headers).get('Idempotency-Key')).not.toBe(
    new Headers(attempts[1]!.headers).get('Idempotency-Key'),
  );
  act(() => root.unmount());
  root = createRoot(host);
  await mount('/trips');
  expect(host.querySelectorAll('[data-trip-open]')).toHaveLength(1);
  expect(
    host.querySelector('[data-trip-open]')?.getAttribute('data-trip-open'),
  ).toBe(bookingId);
  expect(calls('bookings')).toHaveLength(2);
});
test('the same Trips ID refreshes after a provider outcome and posts an isolated cancellation request', async () => {
  await mount(order);
  request.mockResolvedValueOnce(new Response(null, { status: 204 }));
  await click('Provider confirms');
  request.mockResolvedValueOnce(json({ ...booking, status: 'CONFIRMED' }));
  await act(async () => vi.advanceTimersByTimeAsync(2200));
  expect(host.textContent).toContain('Confirmed');
  const dialog = host.querySelector('dialog')!;
  dialog.showModal = () => {
    dialog.open = true;
  };
  dialog.close = () => {
    dialog.open = false;
  };
  await click('Request cancellation');
  expect(dialog.open).toBe(true);
  request
    .mockResolvedValueOnce(
      json({ bookingId, status: 'CANCELLATION_REQUESTED' }, 202),
    )
    .mockResolvedValueOnce(
      json({ ...booking, status: 'CANCELLATION_REQUESTED' }),
    );
  await click('Send request');
  expect(host.textContent).toContain('Waiting for the provider');
  request.mockResolvedValueOnce(
    json({
      ...booking,
      status: 'CANCELLED_BY_CUSTOMER',
      paymentStatus: 'REFUNDED',
    }),
  );
  await act(async () => vi.advanceTimersByTimeAsync(2100));
  expect(host.textContent).toContain('Refunded');
  expect(
    calls('bookings/' + bookingId + '/cancellation-requests'),
  ).toHaveLength(1);
  expect(calls('bookings')).toHaveLength(0);
});

test('a lost cancellation response reuses its key until accepted, then a new request gets a new key', async () => {
  await mount(order);
  const path = 'bookings/' + bookingId + '/cancellation-requests';
  async function send() {
    const dialog = host.querySelector('dialog')!;
    dialog.showModal = () => {
      dialog.open = true;
    };
    dialog.close = () => {
      dialog.open = false;
    };
    await click('Request cancellation');
    await click('Send request');
    return new Headers(calls(path).at(-1)!.headers).get('Idempotency-Key');
  }
  request.mockRejectedValueOnce(new Error('response lost'));
  const original = await send();
  expect(original).toBeTruthy();
  const accepted = () =>
    json({ bookingId, status: 'CANCELLATION_REQUESTED' }, 202);
  request
    .mockResolvedValueOnce(accepted())
    .mockResolvedValueOnce(json({ ...booking, status: 'CONFIRMED' }));
  expect(await send()).toBe(original);
  request.mockResolvedValueOnce(accepted());
  expect(await send()).not.toBe(original);
  expect(calls(path)).toHaveLength(3);
});

test.each([
  { purpose: 'BOOKING' },
  { currency: 'KRW' },
  { amountMinor: 9999 },
  { amountUsd: 99 },
  { paymentId: bookingId },
  { status: 'CAPTURED' },
])('Premium refuses a mismatched payment link %j', async (changed) => {
  request.mockImplementation(async (url) => {
    if (url === '/api/memberships/me') return json(standard);
    if (url === '/api/payments/' + paymentId)
      return json({ ...premiumPayment, ...changed });
    return json({}, 503);
  });
  await mount('/account/premium?paymentId=' + paymentId);
  expect(calls('payments/' + paymentId)).toHaveLength(1);
  expect(host.textContent).not.toContain('Confirm USD 100');
  expect(host.textContent).toContain('could not be verified');
  expect(calls('demo/payments/' + paymentId + '/confirm')).toHaveLength(0);
});

test('a Premium attempt from another tab blocks a second purchase and recovers the original', async () => {
  await mount('/account/premium');
  const key = 'roomscanner:demo:premium:guest-a';
  localStorage.setItem(key, quoteId);
  await act(async () => {
    window.dispatchEvent(
      new StorageEvent('storage', { key, newValue: quoteId }),
    );
  });
  expect(button('Buy Premium').disabled).toBe(true);
  expect(calls('memberships/premium/checkout')).toHaveLength(0);
  await click('Recover original checkout');
  expect(
    new Headers(calls('memberships/premium/checkout')[0]?.headers).get(
      'Idempotency-Key',
    ),
  ).toBe(quoteId);
  expect(location.search).toContain(paymentId);
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url === '/api/payments/' + paymentId
      ? json({ ...premiumPayment, status: 'FAILED' })
      : base(url, init),
  );
  localStorage.removeItem(key + ':payment');
  localStorage.removeItem(key);
  await act(async () => {
    window.dispatchEvent(
      new StorageEvent('storage', { key, oldValue: quoteId }),
    );
  });
  expect(host.textContent).toContain('payment was declined');
  expect(button('Buy Premium').disabled).toBe(false);
  expect(calls('memberships/premium/checkout')).toHaveLength(1);
});

test('a verified Premium decline releases only the failed checkout for retry', async () => {
  await mount('/account/premium');
  await click('Buy Premium');
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/demo/payments/' + paymentId + '/decline')
      return new Response(null, { status: 204 });
    if (url === '/api/payments/' + paymentId)
      return json({ ...premiumPayment, status: 'FAILED' });
    return base(url, init);
  });
  await click('Simulate declined payment');
  expect(host.textContent).toContain('payment was declined');
  expect(host.textContent).not.toContain('Confirm USD 100');
  expect(button('Buy Premium').disabled).toBe(false);
  await click('Buy Premium');
  const purchases = calls('memberships/premium/checkout');
  expect(purchases).toHaveLength(2);
  expect(purchases[0]!.headers).not.toEqual(purchases[1]!.headers);
});

test('Premium starts one purchase and only activates after verification', async () => {
  await mount('/account/premium');
  await click('Buy Premium');
  expect(location.search).toContain(paymentId);
  expect(host.textContent).toContain('Waiting for payment confirmation');
  expect(calls('payments/' + paymentId)).toHaveLength(1);
  request.mockImplementation(async (url) => {
    if (url === '/api/demo/payments/' + paymentId + '/confirm')
      return new Response(null, { status: 204 });
    if (url === '/api/auth/sessions') return json(identityReply());
    if (url === '/api/auth/sessions/current')
      return new Response(null, { status: 204 });
    if (url === '/api/memberships/me') return json(premium);
    return json({}, 503);
  });
  await click('Confirm USD 100');
  expect(
    JSON.parse(
      calls('demo/payments/' + paymentId + '/confirm')[0]!.body as string,
    ),
  ).toEqual({ purpose: 'PREMIUM' });
  expect(host.textContent).toContain('Premium valid until');
  expect(location.search).toBe('');
  expect(calls('memberships/premium/checkout')).toHaveLength(1);
  expect(calls('bookings')).toHaveLength(0);
  await act(async () => navigate('/events/favourites'));
  expect(host.textContent).toContain('Saved events');
  await signOutOf();
  // Guest B has no Premium: the membership check answers Standard for the new session.
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url === '/api/memberships/me' ? json(standard) : base(url, init),
  );
  await act(async () => navigate('/sign-in?returnTo=%2Fevents%2Ffavourites'));
  await signInThroughForm('guest-b');
  expect(location.pathname).toBe('/events/favourites');
  expect(host.textContent).toContain('requires active Premium');
  expect(host.textContent).not.toContain('Saved events');
});

test('Premium access expires in an open tab without depending on a reload or an active network', async () => {
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url === '/api/memberships/me'
      ? json({ ...premium, validUntil: '2026-12-14T03:00:02Z' })
      : base(url, init),
  );
  await mount('/events/favourites');
  expect(host.textContent).toContain('Saved events');
  // Expiry is decided from validUntil in the tab: it makes no new request.
  const before = request.mock.calls.length;
  await act(async () => vi.advanceTimersByTimeAsync(2000));
  expect(host.textContent).toContain('requires active Premium');
  expect(host.textContent).not.toContain('Saved events');
  expect(request.mock.calls).toHaveLength(before);
});

test('a session change clears the previous user’s delayed order and offline prevents payment', async () => {
  let finish!: (response: Response) => void;
  const delayed = new Promise<Response>((resolve) => {
    finish = resolve;
  });
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url === '/api/bookings/' + bookingId ? delayed : base(url, init),
  );
  await mount(order);
  // The session ends while the order is still loading (e.g. signed out in another tab).
  act(() => portalSession.signOut());
  await act(async () => finish(json(booking)));
  expect(host.textContent).not.toContain('Tokyo Double');
  expect(host.textContent).not.toContain(bookingId);
  await act(async () =>
    navigate('/sign-in?returnTo=' + encodeURIComponent(checkout)),
  );
  await signInThroughForm('guest-b');
  expect(location.pathname).toBe('/checkout');
  await advanceCheckout();
  await accept();
  vi.spyOn(window.navigator, 'onLine', 'get').mockReturnValue(false);
  act(() => {
    window.dispatchEvent(new Event('offline'));
  });
  expect(host.textContent).toContain('Offline');
  await click('Pay');
  expect(calls('bookings')).toHaveLength(0);
});

test('a provider refusal before capture permits a fresh quote but never reuses acceptance', async () => {
  await mount(checkout);
  await accept();
  request.mockResolvedValueOnce(
    json({ code: 'ROOM_UNAVAILABLE', message: 'Stay unavailable' }, 422),
  );
  await click('Pay');
  expect(sessionStorage.length).toBe(0);
  expect(host.textContent).toContain('Stay unavailable');
  await click('Refresh quote');
  expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
});

test('Trips links to Checkout and only Checkout confirms the original pending payment', async () => {
  const pending = {
    ...booking,
    status: 'RECONCILING_PAYMENT',
    paymentStatus: 'PROCESSING',
  };
  let confirmed = false;
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/demo/payments/' + paymentId + '/confirm') {
      confirmed = true;
      return new Response(null, { status: 204 });
    }
    if (url === '/api/bookings/' + bookingId)
      return json(confirmed ? booking : pending);
    return base(url, init);
  });
  await mount(order);
  expect(host.textContent).not.toContain('Confirm test payment');
  expect(calls('demo/payments/' + paymentId + '/confirm')).toHaveLength(0);
  await act(async () =>
    host
      .querySelector<HTMLAnchorElement>('a[href^="/checkout?reconcile="]')!
      .click(),
  );
  expect(location.pathname).toBe('/checkout');
  await click('Confirm test payment');
  expect(
    JSON.parse(
      calls('demo/payments/' + paymentId + '/confirm')[0]!.body as string,
    ),
  ).toEqual({ purpose: 'BOOKING' });
  expect(calls('demo/payments/' + paymentId + '/confirm')).toHaveLength(1);
  expect(calls('bookings')).toHaveLength(0);
  expect(host.textContent).toContain('Awaiting provider approval');
});

test('a lost confirmation requires a fresh order read before another payment action', async () => {
  const base = request.getMockImplementation()!;
  const detailPath = 'bookings/' + bookingId;
  const confirmPath = 'demo/payments/' + paymentId + '/confirm';
  let settled = false;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/' + confirmPath) {
      settled = true;
      throw new Error('Response lost');
    }
    if (url === '/api/' + detailPath && !settled)
      return json({
        ...booking,
        status: 'RECONCILING_PAYMENT',
        paymentStatus: 'PROCESSING',
      });
    return base(url, init);
  });
  await mount('/checkout?reconcile=' + bookingId);
  button('Confirm test payment').focus();
  await click('Confirm test payment');
  expect(host.textContent).not.toContain('Confirm test payment');
  expect(host.textContent).toContain('couldn’t verify your payment status');
  expect(document.activeElement).toBe(host.querySelector('h1'));
  button('Check order status').focus();
  await click('Check order status');
  expect(document.activeElement).toBe(host.querySelector('h1'));
  expect(host.textContent).toContain('no longer needs');
  expect(calls(detailPath)).toHaveLength(2);
  expect(calls(confirmPath)).toHaveLength(1);
  expect(calls('bookings')).toHaveLength(0);
});

test('an offline recovery waits for reconnect and retries only the order read', async () => {
  const path = 'bookings/' + bookingId;
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/' + path && calls(path).length === 1)
      return json({}, 503);
    return base(url, init);
  });
  const online = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
  await mount('/checkout?reconcile=' + bookingId);
  expect(host.textContent).toContain('Reconnect to check your payment');
  expect(calls(path)).toHaveLength(0);
  online.mockReturnValue(true);
  await act(async () => window.dispatchEvent(new Event('online')));
  expect(calls(path)).toHaveLength(1);
  await click('Check order status');
  expect(calls(path)).toHaveLength(2);
  expect(host.textContent).toContain('no longer needs');
  expect(calls('bookings')).toHaveLength(0);
});

test('a resolved order in Checkout cannot be confirmed again', async () => {
  await mount('/checkout?reconcile=' + bookingId);
  expect(host.textContent).toContain('no longer needs');
  expect(host.textContent).not.toContain('Confirm test payment');
});

test('pending dispatch retries only the original read and stops automatically', async () => {
  request.mockImplementation(async () =>
    json({ ...booking, status: 'RECONCILING_DISPATCH' }),
  );
  await mount(order);
  const path = 'bookings/' + bookingId;
  expect(calls(path)).toHaveLength(1);
  for (let retry = 0; retry < 6; retry++) {
    await act(async () => {
      await vi.advanceTimersByTimeAsync(2100);
    });
  }
  expect(calls(path)).toHaveLength(5);
  expect(calls('bookings')).toHaveLength(0);
  expect(host.textContent).toContain('Waiting for the provider');
});

test('invalid stay rejected locally and a malformed quote cannot be accepted', async () => {
  await mount(checkout + '&children=-1');
  expect(host.textContent).toContain('Choose valid dates');
  expect(calls('booking-quotes')).toHaveLength(0);
  let malformed = true;
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/booking-quotes' && malformed) {
      malformed = false;
      return json({ ...quote, amountMinor: -1 });
    }
    return base(url, init);
  });
  await act(async () => navigate(checkout));
  await advanceCheckout();
  expect(host.textContent).toContain('The price could not be verified');
  await click('Retry quote');
  expect(host.querySelector('[type=checkbox]')).not.toBeNull();
});

test('a branch stay explains a moved or unreachable room and retries instead of waiting forever', async () => {
  const branch = '01a1f640-bc00-7aaa-8aaa-0c2ace5710e9';
  const base = request.getMockImplementation()!;
  const detail = (branchId: string) =>
    json({
      roomId: stay.roomId,
      branchId,
      roomName: 'Double',
      roomType: 'DOUBLE_BED',
      stockBasis: 'STAY_AVAILABILITY',
      discountPolicy: null,
      images: [],
      amenities: [],
      pricePerNight: 95,
      availableQuantity: 3,
    });
  const discovery = (answer: () => Response | Promise<Response>) =>
    request.mockImplementation(async (url, init) =>
      url.startsWith('/api/providers/') && url.includes('/rooms/')
        ? answer()
        : base(url, init),
    );

  let firstCheck!: (response: Response) => void;
  discovery(() => new Promise<Response>((resolve) => (firstCheck = resolve)));
  await mount(checkout + '&branchId=' + branch);
  const initialStatus = host.querySelector(
    '[aria-label="Confirming the selected branch"] [role="status"]',
  );
  expect(initialStatus?.textContent).toContain(
    'Confirming the selected branch',
  );
  expect(initialStatus?.closest('[aria-busy="true"]')).toBeNull();
  await act(async () =>
    firstCheck(detail('01a1f640-bc00-7bbb-8bbb-0c2ace5710e9')),
  );
  expect(host.textContent).toContain(
    'This room is now listed under another branch',
  );
  expect(host.querySelector('a[href="/search"]')).not.toBeNull();
  expect(calls('booking-quotes')).toHaveLength(0);

  discovery(() => json({ message: 'down' }, 503));
  await act(async () =>
    navigate(checkout + '&branchId=' + branch + '&retry=1'),
  );
  await advanceCheckout();
  expect(host.textContent).toContain('We couldn’t confirm this room right now');
  expect(calls('booking-quotes')).toHaveLength(0);

  // A keyboard user stays on the button when the retry fails again (#284).
  button('Check the room again').focus();
  let release!: (response: Response) => void;
  discovery(() => new Promise<Response>((resolve) => (release = resolve)));
  await click('Check the room again');
  expect(document.activeElement).toBe(button('Check the room again'));
  // While the check runs, its message is read from a section that is not busy.
  const confirming = [...host.querySelectorAll('[role="status"]')].find(
    (node) => node.textContent?.includes('Confirming the selected branch'),
  );
  expect(confirming).toBeDefined();
  expect(confirming?.closest('[aria-busy="true"]')).toBeNull();
  await act(async () => release(json({ message: 'down' }, 503)));
  expect(host.textContent).toContain('We couldn’t confirm this room right now');

  discovery(() => detail(branch));
  await click('Check the room again');
  expect(host.textContent).toContain('Double');
  expect(host.querySelector('[type=checkbox]')).not.toBeNull();
  expect(document.activeElement?.textContent).toBe('Price summary');
});

test.each([false, true])(
  'recovery yielding to a failed room check preserves focus (moved: %s)',
  async (moveFocus) => {
    const branchId = '01a1f640-bc00-7aaa-8aaa-0c2ace5710e9';
    const path = checkout + '&branchId=' + branchId;
    const base = request.getMockImplementation()!;
    let roomDown = false;
    let finish: ((response: Response) => void) | undefined;
    let deferred = false;
    request.mockImplementation(async (url, init) => {
      if (url.startsWith('/api/providers/'))
        return roomDown
          ? json({}, 503)
          : json({
              roomId: stay.roomId,
              branchId,
              roomName: 'Double',
              roomType: 'DOUBLE_BED',
              stockBasis: 'STAY_AVAILABILITY',
              discountPolicy: null,
              images: [],
              amenities: [],
              pricePerNight: 95,
              availableQuantity: 3,
            });
      if (url === '/api/bookings') return json({}, 503);
      if (url.startsWith('/api/demo/recover?'))
        return deferred
          ? new Promise<Response>((resolve) => {
              finish = resolve;
            })
          : json({}, 503);
      return base(url, init);
    });
    await mount(path);
    await accept();
    await click('Pay');
    roomDown = true;
    await act(async () => navigate('/account'));
    await act(async () => navigate(path));
    const recover = button('Recover original order');
    expect(document.activeElement?.textContent).not.toBe(
      'Recover original order',
    );
    deferred = true;
    recover.focus();
    await click('Recover original order');
    const trips = host.querySelector<HTMLAnchorElement>('a[href="/trips"]')!;
    if (moveFocus) trips.focus();
    await act(async () => finish!(json({ code: 'NOT_FOUND' }, 404)));
    expect(document.activeElement).toBe(
      moveFocus ? trips : button('Check the room again'),
    );
    expect(calls('bookings')).toHaveLength(1);
    expect(calls('booking-quotes')).toHaveLength(1);
  },
);

test('a retry that finds the room moved leaves focus on the way out', async () => {
  const base = request.getMockImplementation()!;
  let answer = () => json({ message: 'down' }, 503);
  request.mockImplementation(async (url, init) =>
    url.startsWith('/api/providers/') && url.includes('/rooms/')
      ? answer()
      : base(url, init),
  );
  await mount(checkout + '&branchId=01a1f640-bc00-7bbb-8bbb-0c2ace5710e8');
  answer = () => json({ message: 'gone' }, 404);
  button('Check the room again').focus();
  await click('Check the room again');
  expect(document.activeElement?.textContent).toBe('Find a room');
});

test('checkout reviews the stay and confirms guests before showing the quote', async () => {
  await mount(checkout, false);
  const page = host.querySelector('.stay-checkout')!;
  const progress = page.querySelector('[aria-label="Checkout progress"]')!;
  const section = (id: string) =>
    page.querySelector<HTMLElement>('#checkout-' + id)!;
  expect(section('stay').hidden).toBe(false);
  expect(section('guests').hidden).toBe(true);
  expect(section('payment').hidden).toBe(true);
  expect(calls('booking-quotes')).toHaveLength(0);
  await click('Continue to guests');
  expect(document.activeElement?.textContent).toBe('Confirm your guests');
  expect(calls('booking-quotes')).toHaveLength(0);
  await click('Confirm guests and continue');
  expect(section('guests').hidden).toBe(true);
  expect(section('payment').hidden).toBe(false);
  expect(calls('booking-quotes')).toHaveLength(1);
  for (const [name, id] of [
    ['Stay', 'stay'],
    ['Guests', 'guests'],
    ['Payment', 'payment'],
  ] as const) {
    const control = progress.querySelector<HTMLButtonElement>(
      `button[aria-controls="checkout-${id}"]`,
    )!;
    await act(async () => control.click());
    expect(control.textContent).toContain(name);
    expect(section(id).hidden).toBe(false);
    expect(control.getAttribute('aria-current')).toBe('step');
  }
  expect(calls('booking-quotes')).toHaveLength(1);
  const selection = page.querySelector('[aria-label="Your selection"]')!;
  expect(selection.textContent).toContain('Check-in');
  expect(selection.textContent).toContain('Check-out');
  expect(selection.textContent).toContain('3 nights');
  expect(selection.querySelectorAll('time')).toHaveLength(2);
  const price = page.querySelector('[aria-label="Price summary"]')!;
  expect(price.textContent).toMatch(/USD\s269\.50.*−USD\s10\.00.*USD\s259\.50/);
  const guestDetails = page.querySelector('[aria-label="Guest details"]')!;
  expect(guestDetails.textContent).toMatch(/Adults2Children0Rooms1/);
  expect(page.textContent).toContain('Payment does not guarantee confirmation');
  expect(page.textContent).not.toContain('guest-a');
  expect(page.querySelector('input:not([type=checkbox])')).toBeNull();
  const pay = button('Pay');
  expect(pay.textContent).toMatch(/Pay USD\s259\.50/);
  expect(
    pay.closest('.rs-book-bar')?.querySelector('.rs-figure__value')
      ?.textContent,
  ).toContain('259.50');
  expect(pay.querySelector('.rs-morph')).not.toBeNull();
  expect(
    document.getElementById(pay.getAttribute('aria-describedby')!)?.textContent,
  ).toContain('Accept the total');
  expect(button('Simulate price change').closest('details')?.open).toBe(false);
  expect(calls('bookings')).toHaveLength(0);
});

const checkoutMedia = {
  origin: 'https://local-provider.example',
  pathPrefix: '/api/catalogue-media/',
};
const checkoutCover =
  checkoutMedia.origin + checkoutMedia.pathPrefix + 'cover.webp';

test.each([
  {
    name: 'built-in demo image',
    fixture: true,
    scope: undefined,
    images: [],
    expected: '/src/features/discovery/fixtures/double.webp',
  },
  {
    name: 'configured local image',
    fixture: false,
    scope: JSON.stringify(checkoutMedia),
    images: [checkoutCover],
    expected: checkoutCover,
  },
  {
    name: 'fallback when only a later image is approved',
    fixture: false,
    scope: JSON.stringify(checkoutMedia),
    images: [
      'https://other-provider.example/api/catalogue-media/cover.webp',
      checkoutCover,
    ],
    expected: null,
  },
  {
    name: 'fallback when no scope is configured',
    fixture: false,
    scope: undefined,
    images: [checkoutCover],
    expected: null,
  },
])('checkout shows the $name for the loaded room', async (scenario) => {
  vi.stubEnv('DISCOVERY_FIXTURES', scenario.fixture ? 'true' : undefined);
  vi.stubEnv('VITE_LOCAL_ROOM_MEDIA_SCOPE', scenario.scope);
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url.startsWith('/api/providers/') && url.includes('/rooms/')
      ? json({
          roomId: stay.roomId,
          roomName: 'Tokyo Double Room',
          roomType: 'DOUBLE_BED',
          stockBasis: 'STAY_AVAILABILITY',
          amenities: [],
          pricePerNight: 95,
          availableQuantity: 3,
          discountPolicy: null,
          images: scenario.images,
        })
      : base(url, init),
  );

  await mount(checkout);

  const property = host.querySelector('.checkout-property')!;
  expect(property.textContent).toContain('Tokyo Double Room');
  const image = property.querySelector('img');
  if (scenario.expected === null) {
    expect(image).toBeNull();
  } else {
    expect(image?.getAttribute('src')).toBe(scenario.expected);
    expect(image?.getAttribute('referrerpolicy')).toBe('no-referrer');
    expect(image?.getAttribute('alt')).toBe('');
    await act(() => {
      image!.dispatchEvent(new Event('error'));
    });
    expect(property.querySelector('img')).toBeNull();
  }
  expect(property.querySelector('svg')).not.toBeNull();
});

test('one night in KRW keeps the quoted whole amount and omits a zero discount', async () => {
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url === '/api/booking-quotes'
      ? json({
          ...quote,
          currency: 'KRW',
          amountMinor: 129000,
          discountAmountMinor: 0,
        })
      : base(url, init),
  );
  await mount(
    checkout.replace('2027-01-15', '2027-01-13').replace('JP-TYO', 'KR-SEL'),
  );
  expect(host.textContent).toContain('1 night');
  expect(host.textContent).not.toContain('1 nights');
  expect(
    host.querySelector('[aria-label="Price summary"]')?.textContent,
  ).not.toContain('Discount');
  expect(button('Pay').textContent).toMatch(/Pay KRW\s129,000$/);
});

test('paying before accepting the total says what is missing and sends nothing', async () => {
  await mount(checkout);
  await click('Pay');
  expect(calls('bookings')).toHaveLength(0);
  expect(host.textContent).toContain('Tick the box to accept the total');
  expect(document.activeElement).toBe(
    host.querySelector('input[type="checkbox"]'),
  );
  await accept();
  expect(host.textContent).not.toContain('Tick the box to accept the total');
});

test('checkout shows a skeleton while the quote is loading and an actionable empty state without a selection', async () => {
  await mount('/checkout');
  const empty = host.querySelector('.rs-state--empty');
  expect(empty?.querySelector('a')?.getAttribute('href')).toBe('/search');
  let finish!: (response: Response) => void;
  const base = request.getMockImplementation()!;
  request.mockImplementation((url, init) =>
    url === '/api/booking-quotes'
      ? new Promise<Response>((resolve) => {
          finish = resolve;
        })
      : base(url, init),
  );
  await mount(checkout);
  // The label is in the status before the busy rows.
  const status = host.querySelector(
    '.checkout-payment .rs-skeleton',
  )?.previousElementSibling;
  expect(status?.textContent).toContain('Checking availability and price');
  expect(status?.closest('[aria-busy="true"]')).toBeNull();
  await act(async () => finish(json(quote)));
  expect(button('Pay')).toBeDefined();
});

test('the same pay button shows progress while the booking response is unresolved', async () => {
  let finish!: (response: Response) => void;
  const base = request.getMockImplementation()!;
  request.mockImplementation((url, init) =>
    url === '/api/bookings'
      ? new Promise<Response>((resolve) => {
          finish = resolve;
        })
      : base(url, init),
  );
  await mount(checkout);
  await accept();
  const pay = button('Pay');
  await click('Pay');
  expect(button('Paying…')).toBe(pay);
  expect(pay.getAttribute('aria-disabled')).toBe('true');
  expect(host.querySelector('.rs-state--success')).toBeNull();
  await act(async () => finish(json(receipt, 202)));
  expect(calls('bookings')).toHaveLength(1);
  expect(location.pathname).toBe('/trips/' + bookingId);
});

test('checkout opened offline explains the missing price and loads it after reconnecting', async () => {
  const onLine = vi
    .spyOn(window.navigator, 'onLine', 'get')
    .mockReturnValue(false);
  await mount(checkout);
  expect(calls('booking-quotes')).toHaveLength(0);
  expect(host.textContent).toContain('Reconnect to see the latest price');
  onLine.mockReturnValue(true);
  await act(async () => {
    window.dispatchEvent(new Event('online'));
  });
  expect(calls('booking-quotes')).toHaveLength(1);
  expect(host.querySelector('[type=checkbox]')).not.toBeNull();
});

test('order actions announce what they are doing while a request is in flight', async () => {
  let finish!: (response: Response) => void;
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url === '/api/payments/' + paymentId
      ? new Promise<Response>((resolve) => {
          finish = resolve;
        })
      : base(url, init),
  );
  await mount(order);
  await click('View payment details');
  expect(host.textContent).toContain('Loading payment details…');
  await act(async () =>
    finish(json({ ...premiumPayment, purpose: 'BOOKING', bookingId })),
  );
  expect(host.textContent).not.toContain('Loading payment details…');
});

test('paying the owner before accepting the terms explains what is missing and sends nothing', async () => {
  request.mockImplementation(async () => json(partnerFixture));
  await mount('/trips?partner=' + bookingId);
  const posts = () =>
    request.mock.calls.filter(([, init]) => init?.method === 'POST').length;
  const before = posts();
  await click('Simulate payment to owner');
  expect(posts()).toBe(before);
  expect(host.textContent).toContain('Tick the box to accept the owner');
  expect(document.activeElement).toBe(
    host.querySelector('input[type="checkbox"]'),
  );
  await accept();
  expect(host.textContent).not.toContain('Tick the box to accept the owner');
});

test('a signed-out visitor to Checkout is sent to sign in and Commerce is never called', async () => {
  portalSession.signOut();
  await mount(checkout);
  expect(location.pathname + location.search).toBe(
    '/sign-in?returnTo=' + encodeURIComponent(checkout),
  );
  expect(calls('booking-quotes')).toHaveLength(0);
});

test('Commerce calls carry the Identity token and never a customer identity from the browser', async () => {
  await mount(checkout);
  const headers = calls('booking-quotes')[0]!.headers as Record<string, string>;
  expect(headers.Authorization).toBe('Bearer token-guest-a');
  // The gateway sets the customer from the verified token; the browser cannot claim one.
  expect(
    Object.keys(headers).some((name) => name.toLowerCase() === 'x-customer-id'),
  ).toBe(false);
});

test('a session Identity no longer accepts ends checkout and asks the customer to sign in again', async () => {
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) =>
    url === '/api/booking-quotes' || url === '/api/auth/tokens/refresh'
      ? json({ message: 'Unauthorized' }, 401)
      : base(url, init),
  );
  await mount(checkout);
  expect(calls('auth/tokens/refresh')).toHaveLength(1);
  expect(location.pathname).toBe('/sign-in');
  expect(host.textContent).toContain('To open Checkout, sign in first.');
  expect(calls('bookings')).toHaveLength(0);
});

test('a refused booking stays in recovery after Identity renews the session without replaying the payment', async () => {
  nextCustomer = 'guest-a';
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) => {
    if (url === '/api/bookings') return json({}, 401);
    if (url === '/api/auth/tokens/refresh') return json(identityReply());
    return base(url, init);
  });
  await mount(checkout);
  await accept();
  await click('Pay');
  expect(calls('auth/tokens/refresh')).toHaveLength(1);
  expect(calls('bookings')).toHaveLength(1);
  expect(button('Recover original order').disabled).toBe(false);
  expect(host.textContent).not.toContain('Your session ended');
});

function checkoutDialog(selector: string) {
  const dialog = host.querySelector<HTMLDialogElement>(selector)!;
  dialog.showModal = () => dialog.setAttribute('open', '');
  dialog.close = () => {
    dialog.removeAttribute('open');
    dialog.dispatchEvent(new Event('close'));
  };
  return dialog;
}

test('changing stay dates never leaves the selected hotel, room or branch and replaces the stale quote', async () => {
  const branchId = '01a1f640-bc00-7aaa-8aaa-0c2ace5710e9';
  const path = checkout + '&branchId=' + branchId;
  const base = request.getMockImplementation()!;
  request.mockImplementation(async (url, init) => {
    if (url.startsWith('/api/providers/') && url.includes('/rooms/'))
      return json({
        providerId: stay.providerId,
        roomId: stay.roomId,
        branchId,
        roomName: 'Double',
        roomType: 'DOUBLE_BED',
        stockBasis: 'STAY_AVAILABILITY',
        discountPolicy: null,
        images: [],
        amenities: [],
        pricePerNight: 95,
        availableQuantity: 3,
      });
    return base(url, init);
  });
  await mount(path);
  await accept();
  await act(async () =>
    host
      .querySelector<HTMLButtonElement>(
        'button[aria-controls="checkout-stay"]',
      )!
      .click(),
  );
  const dialog = checkoutDialog('#checkout-stay dialog');
  await click('Change dates');
  await act(async () =>
    dialog
      .querySelector<HTMLButtonElement>('[data-date="2027-01-13"]')!
      .click(),
  );
  await act(async () =>
    dialog
      .querySelector<HTMLButtonElement>('[data-date="2027-01-16"]')!
      .click(),
  );
  await click('Save dates');
  const query = new URLSearchParams(location.search);
  expect(location.pathname).toBe('/checkout');
  for (const [key, value] of Object.entries({
    ...stay,
    checkInDate: '2027-01-13',
    checkOutDate: '2027-01-16',
    branchId,
  }))
    expect(query.get(key)).toBe(String(value));
  expect(document.activeElement?.textContent).toBe('Review your stay');
  expect(calls('booking-quotes')).toHaveLength(1);
  await advanceCheckout();
  expect(JSON.parse(String(calls('booking-quotes')[1]!.body))).toMatchObject({
    ...stay,
    checkInDate: '2027-01-13',
    checkOutDate: '2027-01-16',
  });
  expect(
    host.querySelector<HTMLInputElement>('[type="checkbox"]')?.checked,
  ).toBe(false);
  expect(calls('bookings')).toHaveLength(0);
});

test('party edits are explicit: cancel and no-op preserve terms, invalid counts keep the draft, saving reprices the same room', async () => {
  await mount(checkout);
  await accept();
  const nav = (id: string) =>
    host.querySelector<HTMLButtonElement>(
      `button[aria-controls="checkout-${id}"]`,
    )!;
  await act(async () => nav('guests').click());
  const dialog = checkoutDialog('#checkout-guests dialog');
  const field = (name: string) =>
    dialog.querySelector<HTMLInputElement>(`[name="${name}"]`)!;
  await click('Edit guests and rooms');
  expect(document.activeElement).toBe(field('adults'));
  field('adults').value = '5';
  await act(async () =>
    dialog.querySelector<HTMLButtonElement>('button[type=button]')!.click(),
  );
  await click('Edit guests and rooms');
  expect(field('adults').value).toBe('2');
  const before = location.href;
  await act(async () => dialog.querySelector('form')!.requestSubmit());
  expect(location.href).toBe(before);
  await act(async () => nav('payment').click());
  expect(host.querySelector<HTMLInputElement>('[type=checkbox]')!.checked).toBe(
    true,
  );
  await act(async () => nav('guests').click());
  await click('Edit guests and rooms');
  field('roomQuantity').value = '5';
  await act(async () => dialog.querySelector('form')!.requestSubmit());
  expect(dialog.open).toBe(true);
  expect(document.activeElement).toBe(field('roomQuantity'));
  expect(field('roomQuantity').getAttribute('aria-invalid')).toBe('true');
  field('adults').value = '3';
  field('children').value = '1';
  field('roomQuantity').value = '2';
  await act(async () => dialog.querySelector('form')!.requestSubmit());
  const query = new URLSearchParams(location.search);
  for (const [key, value] of Object.entries({
    ...stay,
    adults: 3,
    children: 1,
    roomQuantity: 2,
  }))
    expect(query.get(key)).toBe(String(value));
  expect(location.pathname).toBe('/checkout');
  expect(document.activeElement?.textContent).toBe('Confirm your guests');
  expect(calls('booking-quotes')).toHaveLength(1);
  await click('Confirm guests and continue');
  expect(JSON.parse(String(calls('booking-quotes')[1]!.body))).toMatchObject({
    ...stay,
    adults: 3,
    children: 1,
    roomQuantity: 2,
  });
  expect(host.querySelector<HTMLInputElement>('[type=checkbox]')?.checked).toBe(
    false,
  );
  expect(calls('bookings')).toHaveLength(0);
});
