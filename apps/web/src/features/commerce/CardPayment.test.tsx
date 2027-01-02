// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { navigate } from '../../app/navigation';
import { PortalRoot } from '../../app/PortalRoot';
import { CommercePortal } from './CommercePortal';
import { portalSession } from '../sign-in/session';
import { bankCheck, mountCard, type Card } from './stripeCard';

vi.mock('./stripeCard', () => ({ mountCard: vi.fn(), bankCheck: vi.fn() }));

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
  paymentStatus: 'PROCESSING',
};
const premiumPayment = {
  paymentId,
  purpose: 'PREMIUM',
  currency: 'USD',
  amountMinor: 10000,
  amountUsd: 100,
  status: 'REQUIRES_ACTION',
  cardAttemptPending: false,
};
const standard = {
  tier: 'STANDARD',
  status: 'ACTIVE',
  startedAt: null,
  validUntil: null,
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
const sent = (path: string) =>
  calls(path).map((init) => JSON.parse(String(init.body)));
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
const settle = () => act(async () => {});
const mount = async (path: string, signed = false) => {
  history.replaceState(null, '', path);
  await act(async () =>
    root.render(
      signed ? (
        <PortalRoot />
      ) : (
        <CommercePortal pages={{ favourites: () => <h1>Saved</h1> }} />
      ),
    ),
  );
  if (host.querySelector('#checkout-stay:not([hidden])')) {
    await click('Continue to guests');
    await click('Confirm guests and continue');
  }
};
const card = {
  token: vi.fn<Card['token']>(),
  challenge: vi.fn<Card['challenge']>(),
  destroy: vi.fn(),
};
let routes: Record<string, () => Response>;

beforeEach(() => {
  document.body.append(host);
  root = createRoot(host);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-12-14T03:00:00Z'));
  vi.stubGlobal('fetch', request);
  // Signed in as Identity would leave it: the token lives in memory only.
  portalSession.signIn({
    accessToken: 'token-guest-a',
    expiresInSeconds: 3600,
    customerId: 'guest-a',
    role: 'CUSTOMER',
  });
  card.token.mockReset().mockResolvedValue('ctoken_card1');
  card.challenge.mockReset().mockResolvedValue();
  card.destroy.mockReset();
  vi.mocked(mountCard).mockReset().mockResolvedValue(card);
  vi.mocked(bankCheck).mockReset().mockResolvedValue();
  routes = {
    '/api/payments/config': () => json({ publishableKey: 'pk_test_room' }),
    '/api/booking-quotes': () => json(quote),
    '/api/bookings': () => json(receipt, 202),
    ['/api/bookings/' + bookingId]: () =>
      json({ ...stay, ...receipt, roomName: 'Tokyo Double', currency: 'USD' }),
    '/api/memberships/me': () => json(standard),
    ['/api/payments/' + paymentId]: () => json(premiumPayment),
    ['/api/payments/' + paymentId + '/next-action']: () => json({}),
    ['/api/payments/' + paymentId + '/verify']: () =>
      json({ status: 'CAPTURED' }),
    ['/api/payments/' + paymentId + '/card']: () =>
      json({ status: 'CAPTURED' }),
  };
  request.mockReset().mockImplementation(async (url) => {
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
    return routes[url]?.() ?? json({ message: 'Unexpected request' }, 503);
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
});

async function acceptQuote(signed = false) {
  await mount(checkout, signed);
  await act(async () => {
    host.querySelector<HTMLInputElement>('[type=checkbox]')!.click();
  });
}

const recovery = '/api/bookings/recovery?quoteId=' + quoteId;
const order = '/trips/' + bookingId;

test('signed checkout recovers a lost reply after reload without submitting again', async () => {
  await acceptQuote(true);
  expect(host.textContent).not.toContain('Demo options');
  routes['/api/bookings'] = () => {
    throw new Error('lost response');
  };
  await click('Pay');
  expect(host.textContent).toContain('Recover original order');
  expect(JSON.stringify(sessionStorage)).not.toContain('ctoken_card1');
  routes[recovery] = () => json({ bookingId, paymentStatus: 'PROCESSING' });
  await act(() => root.unmount());
  root = createRoot(host);
  await mount(checkout, true);
  expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
  expect(calls('bookings')).toHaveLength(1);
  expect(calls('booking-quotes')).toHaveLength(1);
  expect(calls('bookings/recovery?quoteId=' + quoteId)).toHaveLength(1);
  expect(request.mock.calls.some(([url]) => url.startsWith('/api/demo/'))).toBe(
    false,
  );
});

test('signed decline retains the original order until the customer requests and accepts new terms', async () => {
  await acceptQuote(true);
  routes['/api/bookings'] = () =>
    json({ code: 'PAYMENT_DECLINED', message: 'Card declined' }, 402);
  routes[recovery] = () => json({ bookingId, paymentStatus: 'FAILED' });
  await click('Pay');
  expect(host.textContent).toContain('Card declined');
  expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
  await act(() => root.unmount());
  root = createRoot(host);
  await mount(checkout, true);
  expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
  const replacement = {
    ...quote,
    quoteId: crypto.randomUUID(),
    amountMinor: 27000,
  };
  routes['/api/booking-quotes'] = () => json(replacement);
  await click('Review a new quote');
  expect(sent('booking-quotes')[1].refreshOf).toBe(quoteId);
  expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
  expect(calls('bookings')).toHaveLength(1);
  await act(() => root.unmount());
  root = createRoot(host);
  await mount(checkout, true);
  const requests = calls('booking-quotes');
  expect(requests).toHaveLength(3);
  expect(sent('booking-quotes')[2].refreshOf).toBe(quoteId);
  expect(new Headers(requests[2]!.headers).get('Idempotency-Key')).toEqual(
    expect.any(String),
  );
  expect(new Headers(requests[2]!.headers).get('Idempotency-Key')).toBe(
    new Headers(requests[1]!.headers).get('Idempotency-Key'),
  );
  expect(host.textContent).toContain('Previous total');
  expect(host.textContent).toContain('259.50');
  await click('Pay');
  expect(calls('bookings')).toHaveLength(1);
  await act(async () =>
    host.querySelector<HTMLInputElement>('[type=checkbox]')!.click(),
  );
  const retryBookingId = crypto.randomUUID();
  const retryPaymentId = crypto.randomUUID();
  // Commerce allocates new booking/payment IDs for the same original intent.
  routes['/api/bookings'] = () =>
    json(
      {
        ...receipt,
        bookingId: retryBookingId,
        paymentId: retryPaymentId,
        paymentStatus: 'CAPTURED',
      },
      202,
    );
  routes['/api/bookings/' + retryBookingId] = () =>
    json({
      ...stay,
      ...receipt,
      bookingId: retryBookingId,
      paymentId: retryPaymentId,
      status: 'PENDING_APPROVAL',
      paymentStatus: 'CAPTURED',
      roomName: 'Replacement Tokyo Double',
      currency: 'USD',
      amountMinor: replacement.amountMinor,
    });
  await click('Pay');
  expect(sent('bookings').map((body) => body.acceptedQuoteId)).toEqual([
    quoteId,
    replacement.quoteId,
  ]);
  expect(location.pathname).toBe('/trips/' + retryBookingId);
  expect(calls('bookings/' + retryBookingId)).toHaveLength(1);
  expect(host.textContent).toContain('Replacement Tokyo Double');
  expect(host.textContent).toContain('Captured');
  expect(host.textContent).toContain('Awaiting provider approval');
});

test('reload replays the pending replacement request when recovery still finds the failed booking', async () => {
  await acceptQuote(true);
  routes['/api/bookings'] = () =>
    json({ code: 'PAYMENT_DECLINED', message: 'Card declined' }, 402);
  routes[recovery] = () => json({ bookingId, paymentStatus: 'FAILED' });
  await click('Pay');
  const replacement = {
    ...quote,
    quoteId: crypto.randomUUID(),
    amountMinor: 27000,
  };
  routes['/api/booking-quotes'] = () => {
    throw new Error('quote reply lost');
  };
  await click('Review a new quote');
  expect(calls('booking-quotes')).toHaveLength(2);
  const key = new Headers(calls('booking-quotes')[1]!.headers).get(
    'Idempotency-Key',
  );
  routes['/api/booking-quotes'] = () => json(replacement);
  await act(() => root.unmount());
  root = createRoot(host);
  await mount(checkout, true);
  expect(calls('booking-quotes')).toHaveLength(3);
  expect(sent('booking-quotes')[2].refreshOf).toBe(quoteId);
  expect(
    new Headers(calls('booking-quotes')[2]!.headers).get('Idempotency-Key'),
  ).toBe(key);
  expect(host.textContent).toContain('Previous total');
  expect(host.textContent).toContain('259.50');
  await click('Pay');
  expect(calls('bookings')).toHaveLength(1);
});

test('a branch-scoped reload resumes the saved replacement after delayed Discovery', async () => {
  const branchId = '01a1f640-bc00-7aaa-8aaa-0c2ace5710e9';
  const path = checkout + '&branchId=' + branchId;
  const base = request.getMockImplementation()!;
  const detail = () =>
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
  let deferred = false;
  let finish!: (response: Response) => void;
  request.mockImplementation(async (url, init) => {
    if (url.startsWith('/api/providers/') && url.includes('/rooms/')) {
      if (deferred)
        return new Promise<Response>((resolve) => {
          finish = resolve;
        });
      return detail();
    }
    return base(url, init);
  });
  await mount(path, true);
  await act(async () =>
    host.querySelector<HTMLInputElement>('[type=checkbox]')!.click(),
  );
  routes['/api/bookings'] = () =>
    json({ code: 'PAYMENT_DECLINED', message: 'Card declined' }, 402);
  routes[recovery] = () => json({ bookingId, paymentStatus: 'FAILED' });
  await click('Pay');
  routes['/api/booking-quotes'] = () => {
    throw new Error('quote reply lost');
  };
  await click('Review a new quote');
  const key = new Headers(calls('booking-quotes')[1]!.headers).get(
    'Idempotency-Key',
  );
  const replacement = {
    ...quote,
    quoteId: crypto.randomUUID(),
    amountMinor: 27000,
  };
  routes['/api/booking-quotes'] = () => json(replacement);
  deferred = true;
  await act(() => root.unmount());
  root = createRoot(host);
  await mount(path, true);
  expect(calls('booking-quotes')).toHaveLength(2);
  expect(calls('bookings/recovery?quoteId=' + quoteId)).toHaveLength(2);
  await act(async () => finish(detail()));
  expect(calls('booking-quotes')).toHaveLength(3);
  expect(sent('booking-quotes')[2].refreshOf).toBe(quoteId);
  expect(
    new Headers(calls('booking-quotes')[2]!.headers).get('Idempotency-Key'),
  ).toBe(key);
  expect(host.textContent).toContain('Previous total');
  await click('Pay');
  expect(calls('bookings')).toHaveLength(1);
});

test.each(['PRICE_CHANGED', 'QUOTE_EXPIRED'])(
  'replacement payment rejected by %s preserves the original intent after reload',
  async (code) => {
    await acceptQuote(true);
    routes['/api/bookings'] = () =>
      json({ code: 'PAYMENT_DECLINED', message: 'Card declined' }, 402);
    routes[recovery] = () => json({ bookingId, paymentStatus: 'FAILED' });
    await click('Pay');
    const replacement = {
      ...quote,
      quoteId: crypto.randomUUID(),
      amountMinor: 27000,
    };
    routes['/api/booking-quotes'] = () => json(replacement);
    await click('Review a new quote');
    await act(async () =>
      host.querySelector<HTMLInputElement>('[type=checkbox]')!.click(),
    );
    routes['/api/bookings'] = () =>
      json({ code, message: 'Review the new price' }, 409);
    await click('Pay');
    expect(calls('bookings')).toHaveLength(2);
    routes['/api/bookings/recovery?quoteId=' + replacement.quoteId] = () =>
      json({ bookingId, paymentStatus: 'FAILED' });
    const latest = {
      ...quote,
      quoteId: crypto.randomUUID(),
      amountMinor: 28000,
    };
    routes['/api/booking-quotes'] = () => json(latest);
    await act(() => root.unmount());
    root = createRoot(host);
    await mount(checkout, true);
    expect(sent('booking-quotes')[2].refreshOf).toBe(replacement.quoteId);
    expect(host.textContent).toContain('Previous total');
    expect(host.textContent).toContain('270.00');
    await click('Pay');
    expect(calls('bookings')).toHaveLength(2);
    await act(async () =>
      host.querySelector<HTMLInputElement>('[type=checkbox]')!.click(),
    );
    const retryBookingId = crypto.randomUUID();
    routes['/api/bookings'] = () =>
      json(
        {
          ...receipt,
          bookingId: retryBookingId,
          paymentId: crypto.randomUUID(),
          paymentStatus: 'CAPTURED',
        },
        202,
      );
    await click('Pay');
    expect(sent('bookings').map((body) => body.acceptedQuoteId)).toEqual([
      quoteId,
      replacement.quoteId,
      latest.quoteId,
    ]);
    expect(location.pathname).toBe('/trips/' + retryBookingId);
  },
);

test.each([
  [502, 'PRICE_CHANGED'],
  [504, 'QUOTE_EXPIRED'],
  [429, 'OWNER_UNAVAILABLE'],
  [503, 'OWNER_UNAVAILABLE'],
  [409, 'OWNER_UNAVAILABLE'],
  [422, 'PRICE_CHANGED'],
])(
  'a contradictory checkout answer (%s %s) keeps the original payment pending',
  async (status, code) => {
    await acceptQuote(true);
    routes['/api/bookings'] = () =>
      json({ code, message: 'Request a new price' }, status as number);
    await click('Pay');

    expect(host.textContent).toContain(
      'Check the original order before trying again.',
    );
    expect(host.textContent).toContain('Payment may still be processing');
    expect(host.textContent).not.toContain('Refresh quote');
    expect(calls('bookings')).toHaveLength(1);
    expect(calls('booking-quotes')).toHaveLength(1);

    // Only the stored original quote may resolve the uncertain attempt.
    routes[recovery] = () => json({ bookingId, paymentStatus: 'CAPTURED' });
    await click('Recover original order');
    expect(calls('bookings/recovery?quoteId=' + quoteId)).toHaveLength(1);
    expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
    expect(calls('bookings')).toHaveLength(1);
    expect(calls('booking-quotes')).toHaveLength(1);
  },
);

test('an unavailable checkout is recovered before any new price or payment', async () => {
  await acceptQuote(true);
  routes['/api/bookings'] = () =>
    json({ code: 'SERVICE_UNAVAILABLE', message: 'Checkout unavailable' }, 503);
  await click('Pay');
  expect(host.textContent).toContain('Checkout unavailable');
  expect(host.textContent).toContain('Recover original order');
  expect(host.textContent).not.toContain('Refresh quote');

  routes[recovery] = () => json({ bookingId, paymentStatus: 'PROCESSING' });
  await click('Recover original order');
  expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
  expect(calls('bookings')).toHaveLength(1);
  expect(calls('booking-quotes')).toHaveLength(1);
});

test.each([
  [400, 'VALIDATION_FAILED'],
  [422, 'ROOM_UNAVAILABLE'],
])(
  'a declared validation refusal (%s %s) permits a manually refreshed original intent',
  async (status, code) => {
    await acceptQuote(true);
    routes['/api/bookings'] = () =>
      json({ code, message: 'Check your stay' }, status as number);
    await click('Pay');

    expect(host.textContent).toContain('Check your stay');
    expect(host.textContent).not.toContain('Recover original order');
    expect(calls('bookings')).toHaveLength(1);
    expect(calls('booking-quotes')).toHaveLength(1);

    const replacement = { ...quote, quoteId: crypto.randomUUID() };
    routes[recovery] = () => json({ code: 'NOT_FOUND' }, 404);
    routes['/api/booking-quotes'] = () => json(replacement);
    await click('Refresh quote');
    expect(sent('booking-quotes')[1].refreshOf).toBe(quoteId);
    expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
    expect(calls('bookings')).toHaveLength(1);
  },
);

test.each([
  [400, null],
  [422, null],
  [402, null],
  [404, null],
  [400, 'ROOM_UNAVAILABLE'],
  [422, 'VALIDATION_FAILED'],
  [402, 'VALIDATION_FAILED'],
  [404, 'QUOTE_NOT_FOUND'],
])(
  'an unknown checkout refusal (%s %s) never releases recovery',
  async (status, code) => {
    await acceptQuote(true);
    routes['/api/bookings'] = () =>
      code === null
        ? new Response(null, { status: status as number })
        : json({ code }, status as number);
    await click('Pay');
    expect(host.textContent).toContain('Recover original order');
    expect(host.textContent).toContain(
      'Check the original order before trying again.',
    );
    expect(host.textContent).not.toContain('Refresh quote');
    expect(calls('bookings/recovery?quoteId=' + quoteId)).toHaveLength(0);

    routes[recovery] = () => json({ bookingId, paymentStatus: 'PROCESSING' });
    await click('Recover original order');
    expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
    expect(calls('bookings')).toHaveLength(1);
    expect(calls('booking-quotes')).toHaveLength(1);
  },
);

test('a typed checkout rate limit explains the wait without replaying payment', async () => {
  await acceptQuote(true);
  routes['/api/bookings'] = () =>
    new Response(JSON.stringify({ code: 'RATE_LIMITED', message: 'Limit' }), {
      status: 429,
      headers: { 'content-type': 'application/json', 'Retry-After': '25' },
    });
  await click('Pay');
  expect(host.textContent).toContain(
    'Too many attempts. Try again in 25 seconds.',
  );
  expect(host.textContent).toContain('Recover original order');
  await act(async () => vi.advanceTimersByTime(30_000));
  expect(calls('bookings')).toHaveLength(1);
  expect(calls('booking-quotes')).toHaveLength(1);

  routes[recovery] = () => json({ bookingId, paymentStatus: 'PROCESSING' });
  await click('Recover original order');
  expect(host.querySelector('a[href="' + order + '"]')).not.toBeNull();
  expect(calls('bookings')).toHaveLength(1);
});

test.each([
  json({}, 404),
  json({ bookingId, paymentStatus: 'unknown' }),
  json({}, 503),
])(
  'signed recovery stays locked when the original order cannot be verified',
  async (response) => {
    await acceptQuote(true);
    routes['/api/bookings'] = () => {
      throw new Error('lost response');
    };
    await click('Pay');
    routes[recovery] = () => response;
    await click('Recover original order');
    expect(host.textContent).toContain('Recover original order');
    expect(calls('booking-quotes')).toHaveLength(1);
    expect(calls('bookings')).toHaveLength(1);
  },
);

test('signed recovery treats a verified unclaimed quote as a refresh of the same intent', async () => {
  await acceptQuote(true);
  routes['/api/bookings'] = () => {
    throw new Error('lost response');
  };
  await click('Pay');
  routes[recovery] = () => json({ code: 'NOT_FOUND' }, 404);
  routes['/api/booking-quotes'] = () =>
    json({ ...quote, quoteId: crypto.randomUUID() });
  await click('Recover original order');
  expect(sent('booking-quotes')[1].refreshOf).toBe(quoteId);
  expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
  expect(calls('bookings')).toHaveLength(1);
});

test('signed checkout refuses missing card configuration and demo-only partner routes', async () => {
  routes['/api/payments/config'] = () => json({ publishableKey: null });
  await acceptQuote(true);
  expect(host.textContent).not.toContain('Simulated payment');
  expect(host.textContent).toContain('Retry payment options');
  await click('Pay');
  expect(calls('bookings')).toHaveLength(0);
  await act(async () => navigate('/checkout?partner=hanoi'));
  expect(host.textContent).toContain('Choose a stay');
  expect(request.mock.calls.some(([url]) => url.startsWith('/api/demo/'))).toBe(
    false,
  );
});

test('signed checkout separates recovery handles by customer', async () => {
  await acceptQuote(true);
  routes['/api/bookings'] = () => {
    throw new Error('lost response');
  };
  await click('Pay');
  await act(() => root.unmount());
  portalSession.signOut();
  portalSession.signIn({
    accessToken: 'token-guest-b',
    expiresInSeconds: 3600,
    customerId: 'guest-b',
    role: 'CUSTOMER',
  });
  root = createRoot(host);
  await mount(checkout, true);
  expect(calls('bookings/recovery?quoteId=' + quoteId)).toHaveLength(0);
  expect(host.querySelector('a[href="' + order + '"]')).toBeNull();
  expect(calls('bookings')).toHaveLength(1);
});

test('checkout shows Stripe card fields instead of the simulator when a test key is set', async () => {
  await acceptQuote();
  expect(host.textContent).not.toContain('Simulated payment');
  expect(mountCard).toHaveBeenCalledWith(
    'pk_test_room',
    expect.any(HTMLElement),
    25950,
    'USD',
    'checkout',
  );
  await click('Pay');
  expect(sent('bookings')[0]).toMatchObject({
    acceptedQuoteId: quoteId,
    paymentMethodToken: 'ctoken_card1',
  });
  expect(location.pathname).toBe('/trips/' + bookingId);
});

test('checkout keeps the simulator when the card form is unavailable', async () => {
  routes['/api/payments/config'] = () => json({ publishableKey: null });
  await acceptQuote();
  expect(host.textContent).toContain('Simulated payment');
  expect(mountCard).not.toHaveBeenCalled();
});

test('a config outage cannot enable the simulator and can be retried', async () => {
  routes['/api/payments/config'] = () => json({}, 503);
  await acceptQuote();
  expect(host.textContent).not.toContain('Simulated payment');
  expect(host.textContent).not.toContain('Nothing has been charged');
  await click('Pay');
  expect(calls('bookings')).toHaveLength(0);
  routes['/api/payments/config'] = () =>
    json({ publishableKey: 'pk_test_room' });
  await click('Retry payment options');
  expect(mountCard).toHaveBeenCalledOnce();
});

test('a card the form rejects is explained and nothing is sent', async () => {
  card.token.mockRejectedValue(new Error('Your card number is incomplete.'));
  await acceptQuote();
  await click('Pay');
  expect(host.querySelector('[role=alert]')?.textContent).toBe(
    'Your card number is incomplete.',
  );
  expect(calls('bookings')).toHaveLength(0);
});

test('leaving checkout before tokenization finishes saves no attempt and sends no booking', async () => {
  let finish!: (token: string) => void;
  card.token.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    }),
  );
  await acceptQuote();
  await click('Pay');
  expect(card.token).toHaveBeenCalledOnce();
  await act(async () => navigate('/account/premium'));
  await act(async () => finish('ctoken_late'));
  expect(sessionStorage.length).toBe(0);
  expect(calls('bookings')).toHaveLength(0);
  expect(location.pathname).toBe('/account/premium');
});

test('finishing a bank check after leaving checkout preserves the route and original attempt', async () => {
  let finish!: () => void;
  card.challenge.mockReturnValueOnce(
    new Promise((resolve) => {
      finish = resolve;
    }),
  );
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'challenge' });
  await acceptQuote();
  await click('Pay');
  expect(card.challenge).toHaveBeenCalledOnce();
  await act(async () => navigate('/account/premium'));
  await act(async () => finish());
  expect(location.pathname).toBe('/account/premium');
  expect(Object.values(sessionStorage)).toEqual([quoteId]);
  expect(calls('bookings')).toHaveLength(1);
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(0);
});

test('the card form failing to load offers a retry and charges nothing', async () => {
  vi.mocked(mountCard).mockRejectedValueOnce(new Error('blocked'));
  await acceptQuote();
  expect(host.textContent).toContain(
    'The secure card form didn’t load. Nothing has been charged.',
  );
  expect(button('Pay').getAttribute('aria-disabled')).toBe('true');
  await click('Load card form again');
  expect(mountCard).toHaveBeenCalledTimes(2);
  expect(button('Pay').getAttribute('aria-disabled')).toBe('false');
});

test.each([false, true])(
  'a second card form failure preserves focus (moved: %s)',
  async (moveFocus) => {
    vi.mocked(mountCard).mockRejectedValueOnce(new Error('blocked'));
    let reject!: (reason: Error) => void;
    vi.mocked(mountCard).mockReturnValueOnce(
      new Promise((_resolve, fail) => {
        reject = fail;
      }),
    );
    await mount(checkout);
    expect(
      document
        .querySelector('#checkout-payment')
        ?.contains(document.activeElement),
    ).toBe(true);
    const retry = button('Load card form again');
    retry.focus();
    await click('Load card form again');
    const trips = host.querySelector<HTMLAnchorElement>('a[href="/trips"]')!;
    if (moveFocus) trips.focus();
    await act(async () => reject(new Error('still blocked')));
    expect(document.activeElement).toBe(
      moveFocus ? trips : button('Load card form again'),
    );
    expect(calls('bookings')).toHaveLength(0);
    expect(mountCard).toHaveBeenCalledTimes(2);
  },
);

test('a bank check runs in Stripe, then the server reads the outcome from Stripe', async () => {
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'pi_3ds_secret_x' });
  await acceptQuote();
  await click('Pay');
  expect(card.challenge).toHaveBeenCalledWith('pi_3ds_secret_x');
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(1);
  expect(location.pathname).toBe('/trips/' + bookingId);
});

test('an abandoned bank check still asks the server, which records the outcome', async () => {
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'pi_3ds_secret_x' });
  card.challenge.mockRejectedValue(new Error('Authentication failed.'));
  await acceptQuote();
  await click('Pay');
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(1);
  expect(location.pathname).toBe('/trips/' + bookingId);
});

test('Premium pays the USD 100 order with the card form', async () => {
  await mount('/account/premium?paymentId=' + paymentId);
  await settle();
  expect(host.textContent).not.toContain('Simulate declined payment');
  expect(mountCard).toHaveBeenCalledWith(
    'pk_test_room',
    expect.any(HTMLElement),
    10000,
    'USD',
    undefined,
  );
  routes['/api/memberships/me'] = () =>
    json({
      tier: 'PREMIUM',
      status: 'ACTIVE',
      startedAt: '2026-12-14T03:00:00Z',
      validUntil: '2027-12-14T03:00:00Z',
    });
  await click('Pay USD 100');
  expect(sent('payments/' + paymentId + '/card')).toEqual([
    { paymentMethodToken: 'ctoken_card1' },
  ]);
  expect(calls('demo/payments/' + paymentId + '/confirm')).toHaveLength(0);
});

test('Premium finishes a bank check before checking the membership', async () => {
  routes['/api/payments/' + paymentId + '/card'] = () =>
    json({ status: 'REQUIRES_ACTION' });
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'pi_3ds_secret_y' });
  await mount('/account/premium?paymentId=' + paymentId);
  await settle();
  await click('Pay USD 100');
  expect(card.challenge).toHaveBeenCalledWith('pi_3ds_secret_y');
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(1);
});

test('Premium offers a new purchase as soon as a bank check fails', async () => {
  const payment = '/api/payments/' + paymentId;
  localStorage.setItem('roomscanner:demo:premium:guest-a', 'attempt-1');
  localStorage.setItem('roomscanner:demo:premium:guest-a:payment', paymentId);
  routes[payment + '/card'] = () => json({ status: 'REQUIRES_ACTION' });
  routes[payment + '/next-action'] = () => json({ clientSecret: 'challenge' });
  routes[payment + '/verify'] = () => json({ status: 'FAILED' });
  card.challenge.mockRejectedValue(new Error('Authentication failed.'));
  await mount('/account/premium?paymentId=' + paymentId);
  await settle();
  routes[payment] = () => json({ ...premiumPayment, status: 'FAILED' });
  await click('Pay USD 100');
  await settle();
  expect(host.textContent).toContain('The payment was declined.');
  expect(host.textContent).not.toContain('Finish bank check');
  expect(button('Buy Premium').disabled).toBe(false);
});

test.each(['Check membership status', 'Finish bank check'])(
  'a Premium card request lost before reaching Commerce can be retried with %s',
  async (action) => {
    const payment = '/api/payments/' + paymentId;
    routes[payment + '/card'] = () => json({}, 503);
    routes[payment + '/verify'] = () =>
      json({ code: 'PAYMENT_NOT_STARTED' }, 409);
    await mount('/account/premium?paymentId=' + paymentId);
    await settle();
    await click('Pay USD 100');
    expect(host.textContent).not.toContain('Pay USD 100');
    await click(action);
    await settle();
    expect(host.textContent).toContain('Pay USD 100');
    expect(calls('payments/' + paymentId + '/card')).toHaveLength(1);
  },
);

test('Premium explains an unconfirmed payment without offering a second charge', async () => {
  routes['/api/payments/' + paymentId + '/card'] = () =>
    json(
      {
        code: 'PAYMENT_UNVERIFIED',
        message:
          'We couldn’t confirm the payment with the bank yet. Check its status before paying again.',
      },
      503,
    );
  await mount('/account/premium?paymentId=' + paymentId);
  await settle();
  await click('Pay USD 100');
  expect(host.querySelector('[role=alert]')?.textContent).toContain(
    'Check its status before paying again.',
  );
  expect(host.textContent).not.toContain('Pay USD 100');
  expect(button('Buy Premium').disabled).toBe(true);
  routes['/api/payments/' + paymentId] = () =>
    json({ ...premiumPayment, cardAttemptPending: true });
  await click('Check membership status');
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(1);
  expect(host.textContent).not.toContain('Pay USD 100');
  expect(calls('payments/' + paymentId + '/card')).toHaveLength(1);
});

test('Premium resumes an abandoned bank check after reload without taking another card', async () => {
  const path = '/account/premium?paymentId=' + paymentId;
  const payment = '/api/payments/' + paymentId;
  routes[payment + '/card'] = () => json({ status: 'REQUIRES_ACTION' });
  routes[payment + '/next-action'] = () => json({ clientSecret: 'challenge' });
  card.challenge.mockRejectedValue(new Error('Bank check closed.'));
  await mount(path);
  routes[payment] = () => json({ ...premiumPayment, cardAttemptPending: true });
  await click('Pay USD 100');
  expect(host.textContent).not.toContain('Pay USD 100');
  act(() => root.unmount());
  root = createRoot(host);
  await mount(path);
  expect(mountCard).toHaveBeenCalledOnce();
  await click('Finish bank check');
  expect(bankCheck).toHaveBeenCalledWith('pk_test_room', 'challenge');
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(2);
  expect(card.token).toHaveBeenCalledOnce();
  expect(calls('payments/' + paymentId + '/card')).toHaveLength(1);
});

test('Premium accepts fresh details after the processor proves no charge was made', async () => {
  routes['/api/payments/' + paymentId + '/card'] = () =>
    json(
      { code: 'VALIDATION_FAILED', message: 'Enter your card details again.' },
      400,
    );
  await mount('/account/premium?paymentId=' + paymentId);
  await click('Pay USD 100');
  expect(button('Pay USD 100').getAttribute('aria-disabled')).toBe('false');
});

const awaitBankCheck = () => {
  routes['/api/bookings/' + bookingId] = () =>
    json({
      ...stay,
      ...receipt,
      status: 'RECONCILING_PAYMENT',
      roomName: 'Tokyo Double',
      currency: 'USD',
      amountMinor: 25950,
    });
};

test.each([true, false])(
  'signed recovery displays a final status only after verified detail (available=%s)',
  async (available) => {
    let complete!: (value: Response) => void;
    const detail = new Promise<Response>((resolve) => {
      complete = resolve;
    });
    const usual = request.getMockImplementation()!;
    request.mockImplementation((url, init) =>
      url === '/api/bookings/' + bookingId ? detail : usual(url, init),
    );
    await mount('/checkout?reconcile=' + bookingId, true);
    expect(host.textContent).toContain('Checking your original payment');
    const final = 'This order no longer needs payment confirmation.';
    expect(host.textContent).not.toContain(final);
    await act(async () =>
      complete(
        available
          ? json({
              ...stay,
              ...receipt,
              status: 'CONFIRMED',
              paymentStatus: 'CAPTURED',
              currency: 'USD',
              amountMinor: 25950,
            })
          : json({}, 503),
      ),
    );
    expect(host.textContent?.includes(final)).toBe(available);
    if (!available) expect(host.querySelector('[role=alert]')).not.toBeNull();
  },
);

test('signed Trips resumes the bank check for the owned order without a new payment', async () => {
  awaitBankCheck();
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'pi_3ds_secret_z' });
  await mount(order, true);
  const link = host.querySelector<HTMLAnchorElement>(
    'a[href="/checkout?reconcile=' + bookingId + '"]',
  )!;
  await act(async () => link.click());
  await click('Finish bank check');
  expect(bankCheck).toHaveBeenCalledWith('pk_test_room', 'pi_3ds_secret_z');
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(1);
  expect(calls('bookings')).toHaveLength(0);
  expect(location.pathname).toBe(order);
});

test("recovering a card payment resumes Stripe's bank check, never the demo confirmation", async () => {
  awaitBankCheck();
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'pi_3ds_secret_z' });
  await mount('/checkout?reconcile=' + bookingId);
  expect(host.textContent).not.toContain('Confirm test payment');
  await click('Finish bank check');
  expect(bankCheck).toHaveBeenCalledWith('pk_test_room', 'pi_3ds_secret_z');
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(1);
  expect(calls('demo/payments/' + paymentId + '/confirm')).toHaveLength(0);
  expect(location.pathname).toBe('/trips/' + bookingId);
});

test('Premium shows a decline found after reload when no bank check remains', async () => {
  const payment = '/api/payments/' + paymentId;
  localStorage.setItem('roomscanner:demo:premium:guest-a', 'attempt-1');
  localStorage.setItem('roomscanner:demo:premium:guest-a:payment', paymentId);
  routes[payment] = () => json({ ...premiumPayment, cardAttemptPending: true });
  routes[payment + '/verify'] = () => {
    routes[payment] = () => json({ ...premiumPayment, status: 'FAILED' });
    return json({ status: 'FAILED' });
  };
  await mount('/account/premium?paymentId=' + paymentId);
  await settle();
  await click('Finish bank check');
  await settle();
  expect(bankCheck).not.toHaveBeenCalled();
  expect(host.textContent).toContain('The payment was declined.');
  expect(button('Buy Premium').disabled).toBe(false);
  expect(calls('payments/' + paymentId + '/card')).toHaveLength(0);
});

test('booking recovery opens the order another tab already paid', async () => {
  awaitBankCheck();
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'challenge' });
  vi.mocked(bankCheck).mockRejectedValue(new Error('Already completed.'));
  await mount('/checkout?reconcile=' + bookingId);
  await click('Finish bank check');
  expect(location.pathname).toBe('/trips/' + bookingId);
  expect(calls('bookings')).toHaveLength(0);
});

test('booking recovery reads the outcome when no bank check remains', async () => {
  awaitBankCheck();
  await mount('/checkout?reconcile=' + bookingId);
  await click('Finish bank check');
  expect(bankCheck).not.toHaveBeenCalled();
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(1);
  expect(location.pathname).toBe('/trips/' + bookingId);
});

test('an unverified booking payment stays pending and can be checked again', async () => {
  awaitBankCheck();
  routes['/api/payments/' + paymentId + '/verify'] = () =>
    json({ status: 'PROCESSING' });
  await mount('/checkout?reconcile=' + bookingId);
  await click('Finish bank check');
  expect(location.pathname).toBe('/checkout');
  expect(host.querySelector('[role=alert]')?.textContent).toContain(
    'still being checked',
  );
  await click('Finish bank check');
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(2);
  expect(calls('bookings')).toHaveLength(0);
});

test('booking recovery opens the order when the bank check failed', async () => {
  awaitBankCheck();
  routes['/api/payments/' + paymentId + '/verify'] = () =>
    json({ status: 'FAILED' });
  await mount('/checkout?reconcile=' + bookingId);
  await click('Finish bank check');
  expect(location.pathname).toBe('/trips/' + bookingId);
});

test('a closed bank check with no recorded outcome asks for a status retry', async () => {
  awaitBankCheck();
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'challenge' });
  routes['/api/payments/' + paymentId + '/verify'] = () =>
    json({ status: 'PROCESSING' });
  vi.mocked(bankCheck).mockRejectedValue(new Error('Bank check closed.'));
  await mount('/checkout?reconcile=' + bookingId);
  await click('Finish bank check');
  expect(location.pathname).toBe('/checkout');
  expect(host.querySelector('[role=alert]')?.textContent).toContain(
    'still being checked',
  );
  expect(button('Finish bank check').disabled).toBe(false);
});

test('checkout skips the bank check when the booking is already paid', async () => {
  routes['/api/bookings'] = () =>
    json({ ...receipt, paymentStatus: 'CAPTURED' }, 202);
  await acceptQuote();
  await click('Pay');
  expect(location.pathname).toBe('/trips/' + bookingId);
  expect(calls('payments/' + paymentId + '/next-action')).toHaveLength(0);
  expect(calls('payments/' + paymentId + '/verify')).toHaveLength(0);
});

function holdBankCheck() {
  let finish = () => {};
  routes['/api/payments/' + paymentId + '/next-action'] = () =>
    json({ clientSecret: 'challenge' });
  vi.mocked(bankCheck).mockImplementation(
    () => new Promise<void>((resolve) => (finish = resolve)),
  );
  return () => act(async () => finish());
}

test.each(['booking', 'Premium'])(
  'an unresolved %s bank check keeps keyboard focus on its retry button',
  async (purpose) => {
    if (purpose === 'booking') awaitBankCheck();
    const payment = '/api/payments/' + paymentId;
    routes[payment] = () =>
      json({ ...premiumPayment, cardAttemptPending: true });
    routes[payment + '/verify'] = () => json({ status: 'PROCESSING' });
    const finish = holdBankCheck();
    await mount(
      purpose === 'booking'
        ? '/checkout?reconcile=' + bookingId
        : '/account/premium?paymentId=' + paymentId,
    );
    await settle();
    const retry = button('Finish bank check');
    retry.focus();
    await click('Finish bank check');
    // A disabled button loses focus in browsers, so it stays focusable and ignores repeats.
    expect(retry.disabled).toBe(false);
    expect(retry.getAttribute('aria-disabled')).toBe('true');
    await click('Finish bank check');
    expect(bankCheck).toHaveBeenCalledTimes(1);
    await finish();
    await settle();
    expect(document.activeElement).toBe(button('Finish bank check'));
    expect(retry.getAttribute('aria-disabled')).toBe('false');
  },
);

test.each(['Pay USD 100', 'Finish bank check'])(
  'a Premium decline after %s moves focus to Buy Premium',
  async (action) => {
    const payment = '/api/payments/' + paymentId;
    localStorage.setItem('roomscanner:demo:premium:guest-a', 'attempt-1');
    localStorage.setItem('roomscanner:demo:premium:guest-a:payment', paymentId);
    const pending = action === 'Finish bank check';
    routes[payment] = () =>
      json({ ...premiumPayment, cardAttemptPending: pending });
    routes[payment + '/card'] = () => json({ status: 'FAILED' });
    routes[payment + '/verify'] = () => json({ status: 'FAILED' });
    await mount('/account/premium?paymentId=' + paymentId);
    await settle();
    routes[payment] = () => json({ ...premiumPayment, status: 'FAILED' });
    button(action).focus();
    await click(action);
    await settle();
    expect(document.activeElement).toBe(button('Buy Premium'));
  },
);

test.each([
  ['Pay USD 100', 'Finish bank check'],
  ['Finish bank check', 'Pay USD 100'],
])(
  'when Premium replaces %s, focus moves to %s',
  async (action, replacement) => {
    const payment = '/api/payments/' + paymentId;
    const paying = action === 'Pay USD 100';
    routes[payment] = () =>
      json({ ...premiumPayment, cardAttemptPending: !paying });
    routes[payment + '/card'] = () => json({ status: 'PROCESSING' });
    routes[payment + '/verify'] = () =>
      json({ code: 'PAYMENT_NOT_STARTED' }, 409);
    await mount('/account/premium?paymentId=' + paymentId);
    await settle();
    routes[payment] = () =>
      json({ ...premiumPayment, cardAttemptPending: paying });
    button(action).focus();
    await click(action);
    await settle();
    expect(document.activeElement).toBe(button(replacement));
  },
);

test('opening an already declined Premium payment does not move focus', async () => {
  routes['/api/payments/' + paymentId] = () =>
    json({ ...premiumPayment, status: 'FAILED' });
  await mount('/account/premium?paymentId=' + paymentId);
  await settle();
  expect(host.textContent).toContain('The payment was declined.');
  expect(document.activeElement).not.toBe(button('Buy Premium'));
});

test('offline remount keeps the original order on Payment through reconnection and explicit recovery', async () => {
  await acceptQuote(true);
  routes['/api/bookings'] = () => {
    throw new Error('lost');
  };
  await click('Pay');
  const connection = vi
    .spyOn(navigator, 'onLine', 'get')
    .mockReturnValue(false);
  try {
    await act(() => root.unmount());
    root = createRoot(host);
    await mount(checkout, true);
    const progress = (id: string) =>
      host.querySelector<HTMLButtonElement>(
        `button[aria-controls="checkout-${id}"]`,
      )!;
    expect(progress('stay').disabled).toBe(true);
    expect(progress('guests').disabled).toBe(true);
    expect(progress('payment').disabled).toBe(false);
    await act(async () => {
      progress('guests').click();
      progress('stay').click();
    });
    expect(host.querySelector<HTMLElement>('#checkout-payment')?.hidden).toBe(
      false,
    );
    expect(host.textContent).toContain(
      'Reconnect to check your original order.',
    );
    expect(button('Recover original order').getAttribute('aria-disabled')).toBe(
      'true',
    );
    expect(calls('bookings/recovery?quoteId=' + quoteId)).toHaveLength(0);
    routes[recovery] = () => json({ code: 'UNAVAILABLE' }, 503);
    connection.mockReturnValue(true);
    await act(async () => {
      window.dispatchEvent(new Event('online'));
    });
    expect(progress('payment').getAttribute('aria-current')).toBe('step');
    expect(button('Recover original order').closest('[hidden]')).toBeNull();
    expect(button('Recover original order').getAttribute('aria-disabled')).toBe(
      'false',
    );
    expect(calls('bookings/recovery?quoteId=' + quoteId)).toHaveLength(1);
    routes[recovery] = () => json({ bookingId, paymentStatus: 'PROCESSING' });
    await click('Recover original order');
    expect(
      host.querySelector('a[href="' + order + '"]')?.closest('[hidden]'),
    ).toBeNull();
    expect(calls('bookings/recovery?quoteId=' + quoteId)).toHaveLength(2);
    expect(calls('bookings')).toHaveLength(1);
    expect(calls('booking-quotes')).toHaveLength(1);
  } finally {
    connection.mockRestore();
  }
});
