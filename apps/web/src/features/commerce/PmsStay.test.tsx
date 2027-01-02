// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { navigate } from '../../app/navigation';
import { portalSession } from '../sign-in/session';
import { CommercePortal } from './CommercePortal';
import { leavePortal } from './leavePortal';

vi.mock('./leavePortal', () => ({ leavePortal: vi.fn() }));

const id = '019af234-5100-7000-8d00-000000000001';
const nextId = '019af234-5100-7000-8d00-000000000002';
const page = '/trips?partner=' + id;
const form = '/checkout?partner=hanoi';
const asked = {
  orderId: id,
  squadCode: 'SQUAD-9',
  stay: {
    providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
    roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
    cityCode: 'VN-HAN',
    checkInDate: '2027-01-12',
    checkOutDate: '2027-01-15',
    roomQuantity: 1,
    adults: 2,
    children: 0,
  },
  replacesOrderId: null,
  status: 'QUOTE_PENDING',
  failureCode: null,
  amountMinor: null,
  currency: null,
  cancellationPolicy: null,
  expiresAt: null,
  paymentStatus: 'UNPAID',
  pmsBookingId: null,
  bookingId: null,
  cancellation: null,
  cancellationRefusal: null,
  denyReason: null,
  cancelledBy: null,
  cancellationReason: null,
  refundAmountMinor: null,
  refundFailure: null,
  paymentOpened: false,
};
const quoted = {
  ...asked,
  status: 'QUOTED',
  amountMinor: 36000,
  currency: 'USD',
  cancellationPolicy: 'Free cancellation before check-in.',
  expiresAt: '2026-12-14T03:10:00Z',
};
const opened = {
  ...quoted,
  paymentOpened: true,
  paymentStatus: 'UNVERIFIED',
};
const waiting = {
  ...opened,
  status: 'OUTCOME_UNKNOWN',
  paymentStatus: 'UNVERIFIED',
};
const confirmed = {
  ...opened,
  status: 'CONFIRMED',
  paymentStatus: 'PAID',
  pmsBookingId: 'pms-1',
  bookingId: '019af234-5100-7000-8d00-000000000009',
};

const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
let current: Record<string, unknown>;
/** Replies by "METHOD path" under /api/demo/partner. Reading the order returns `current`. */
let replies: Record<string, (body: unknown) => Response | Promise<Response>>;
const request = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();
const json = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), {
    status,
    headers: { 'content-type': 'application/json' },
  });
const lost = () => Promise.reject(new TypeError('Failed to fetch'));

function sent(method: string, path: string) {
  return request.mock.calls
    .filter(
      ([url, init]) =>
        url === '/api/demo/partner' + path && (init.method ?? 'GET') === method,
    )
    .map(([, init]) => init);
}
const body = (init?: RequestInit) => JSON.parse(String(init?.body));
const key = (init: RequestInit) =>
  new Headers(init.headers).get('Idempotency-Key');

function control(text: string) {
  return Array.from(host.querySelectorAll<HTMLElement>('button, a')).find(
    (element) => element.textContent?.trim().startsWith(text),
  );
}
const click = (text: string) =>
  act(async () => {
    const element = control(text);
    if (!element) throw new Error(text + ' not found in ' + host.textContent);
    element.focus();
    element.click();
  });
const wait = (ms: number) =>
  act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
const heading = () => host.querySelector('.purchase-summary h2')?.textContent;
const text = () => host.textContent;
const alert = () => host.querySelector('[role=alert]')?.textContent;
const field = (name: string) =>
  host.querySelector('form')!.elements.namedItem(name) as HTMLInputElement;

async function fill(values: Record<string, string>) {
  await act(async () => {
    for (const [name, value] of Object.entries(values)) {
      const input = field(name);
      const prototype = Object.getPrototypeOf(input);
      Object.getOwnPropertyDescriptor(prototype, 'value')!.set!.call(
        input,
        value,
      );
      const event = input.tagName === 'SELECT' ? 'change' : 'input';
      input.dispatchEvent(new Event(event, { bubbles: true }));
    }
  });
}
const guest = {
  fullName: 'Linh Nguyen',
  email: 'linh.nguyen@mail.example',
  'phone.dialCode': '+84',
  'phone.number': '90 123 4567',
  countryCode: 'VN',
};
const submit = () =>
  act(async () => host.querySelector('form')!.requestSubmit());

async function mount(path: string) {
  history.replaceState(null, '', path);
  await act(async () => root.render(<CommercePortal />));
}
async function setOnline(online: boolean) {
  vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(online);
  await act(async () => {
    window.dispatchEvent(new Event(online ? 'online' : 'offline'));
  });
}

beforeEach(() => {
  document.body.append(host);
  root = createRoot(host);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-12-14T03:00:00Z'));
  vi.stubGlobal('fetch', request);
  portalSession.signIn({
    accessToken: 'token-guest',
    expiresInSeconds: 3600,
    customerId: 'guest-' + crypto.randomUUID(),
    role: 'CUSTOMER',
  });
  current = asked;
  replies = {};
  request.mockReset().mockImplementation(async (url, init) => {
    const path = url.replace('/api/demo/partner', '');
    const reply = replies[(init.method ?? 'GET') + ' ' + path];
    if (reply) return reply(init.body && body(init));
    if (path === '/link') return json({ mode: 'PMS' });
    if (path === '/' + id) return json(current);
    return json({});
  });
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  portalSession.signOut();
  vi.mocked(leavePortal).mockClear();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

// --- asking for a price ---

test('the guest form names every problem, focuses the first one and sends nothing', async () => {
  await mount(form);
  await submit();
  expect(text()).toContain('Enter the guest’s full name');
  expect(text()).toContain('Enter an email like name@example.com');
  expect(text()).toContain('Select a country');
  expect(document.activeElement).toBe(field('fullName'));
  expect(sent('POST', '')).toHaveLength(0);

  await fill({ fullName: 'Linh Nguyen' });
  expect(text()).not.toContain('Enter the guest’s full name');
});

test('a field is checked when the guest leaves it, not while they type', async () => {
  await mount(form);
  await act(async () => field('email').focus());
  await fill({ email: 'linh@' });
  expect(text()).not.toContain('Enter an email like');
  await act(async () => field('email').blur());
  expect(text()).toContain('Enter an email like');
  expect(field('email').getAttribute('aria-invalid')).toBe('true');
});

test('a price request sends the stay and the guest, then the page shows the price by itself', async () => {
  replies['POST '] = () => json(asked);
  await mount(form);
  await fill(guest);
  await submit();
  expect(body(sent('POST', '')[0])).toEqual({
    stay: {
      ...asked.stay,
      checkInDate: '2026-12-21',
      checkOutDate: '2026-12-22',
    },
    squadCode: 'SQUAD-9',
    guest: {
      fullName: 'Linh Nguyen',
      email: 'linh.nguyen@mail.example',
      phone: '+84901234567',
      countryCode: 'VN',
    },
  });
  expect(location.search).toBe('?partner=' + id);
  expect(heading()).toBe('Asking the hotel for a price');

  current = quoted;
  await wait(2000);
  expect(heading()).toBe('Review your price');
  expect(text()).toMatch(/USD\s360.00/);
  expect(text()).toContain('Free cancellation before check-in.');
});

test('a lost reply reuses its key for the same request and takes a new one after a change', async () => {
  replies['POST '] = lost;
  await mount(form);
  await fill(guest);
  await submit();
  expect(alert()).toContain('Connection interrupted');
  await submit();
  await fill({ fullName: 'Minh Tran' });
  await submit();
  const [first, retry, changed] = sent('POST', '').map(key);
  expect(first).toMatch(/^[0-9a-f-]{36}$/);
  expect(retry).toBe(first);
  expect(changed).not.toBe(first);
});

test.each([
  [
    { checkOut: '2026-12-21' },
    'checkOut',
    'Choose a check-out date after check-in.',
  ],
  [{ checkOut: '2027-03-01' }, 'checkOut', 'Book at most 30 nights.'],
  [{ checkIn: '2026-12-01' }, 'checkIn', 'Choose a check-in date from today.'],
  [{ checkIn: '' }, 'checkIn', 'Choose a check-in date.'],
  [{ checkOut: '' }, 'checkOut', 'Choose a check-out date.'],
  [
    { children: '' },
    'children',
    'Enter a whole number from 0 to 8 for children.',
  ],
  [{ rooms: '5' }, 'rooms', 'Enter a whole number from 1 to 4 for rooms.'],
  [{ adults: '9' }, 'adults', 'Enter a whole number from 1 to 8 for adults.'],
  [{ adults: '5' }, 'rooms', 'Choose one or two guests per room.'],
  [
    { adults: '0', children: '2' },
    'adults',
    'Enter a whole number from 1 to 8 for adults.',
  ],
])(
  'an impossible stay %j is explained before it is sent',
  async (change, name, message) => {
    await mount(form);
    await fill({ ...guest, ...change });
    await submit();
    expect(text()).toContain(message);
    expect(document.activeElement).toBe(field(name));
    expect(field(name).getAttribute('aria-invalid')).toBe('true');
    expect(sent('POST', '')).toHaveLength(0);
  },
);

test('an owner who never answered can be asked again without the guest’s details', async () => {
  current = { ...asked, status: 'QUOTE_UNANSWERED' };
  replies['POST /' + id + '/quote'] = () => json(asked);
  await mount(page);
  expect(heading()).toBe('The hotel hasn’t answered');
  await click('Ask again');
  expect(sent('POST', '/' + id + '/quote')).toHaveLength(1);
  expect(heading()).toBe('Asking the hotel for a price');
});

test('a new price keeps the dates and guest, and closes the earlier order', async () => {
  replies['POST '] = () => json(asked);
  await mount(form);
  await fill(guest);
  await submit();
  current = { ...quoted, status: 'EXPIRED' };
  await wait(2000);
  expect(heading()).toBe('This price expired');
  replies['POST '] = () => json({ ...asked, orderId: nextId });
  replies['GET /' + nextId] = () => json({ ...asked, orderId: nextId });
  await act(async () =>
    navigate(control('Get a new price')!.getAttribute('href')!),
  );
  expect(field('checkIn').value).toBe('2027-01-12');
  expect(field('email').value).toBe(guest.email);
  expect(field('phone.dialCode').value).toBe('+84');
  await submit();
  expect(body(sent('POST', '')[1]).replacesOrderId).toBe(id);
  expect(location.search).toBe('?partner=' + nextId);
});

test.each([
  ['NOT_ENOUGH_ROOMS', nextId],
  ['PREVIOUS_ORDER_PAID', undefined],
])(
  'after a refusal with %s the next request replaces %s',
  async (failureCode, replaces) => {
    current = {
      ...asked,
      status: 'QUOTE_REFUSED',
      failureCode,
      replacesOrderId: nextId,
    };
    replies['POST '] = () => json(asked);
    await mount(form + '&from=' + id);
    await fill(guest);
    await submit();
    expect(body(sent('POST', '')[0]).replacesOrderId).toBe(replaces);
  },
);

test.each([
  ['pending', asked],
  ['opened', opened],
  ['being booked', waiting],
  ['booked', confirmed],
  ['replaced', { ...quoted, status: 'SUPERSEDED' }],
  ['cancelled', { ...confirmed, status: 'CANCELLED' }],
])(
  'a stay that is %s can’t be asked for again from its old link',
  async (_, order) => {
    current = order;
    await mount(form + '&from=' + id);
    expect(location.pathname + location.search).toBe(page);
  },
);

test('an unopened price is closed by the new request, and Back does not return to the form', async () => {
  current = quoted;
  replies['POST '] = () => json({ ...asked, orderId: nextId });
  await mount(form + '&from=' + id);
  await fill(guest);
  const entries = history.length;
  await submit();
  expect(body(sent('POST', '')[0]).replacesOrderId).toBe(id);
  expect(location.search).toBe('?partner=' + nextId);
  expect(history.length).toBe(entries);
});

test('a form left open can’t replace a price whose payment page was opened since', async () => {
  current = quoted;
  await mount(form + '&from=' + id);
  await fill(guest);
  current = opened;
  await submit();
  expect(sent('POST', '')).toHaveLength(0);
  expect(location.pathname + location.search).toBe(page);
});

test('a lost reply is retried as the same request although the earlier order is closed', async () => {
  current = quoted;
  replies['POST '] = () => {
    current = { ...quoted, status: 'SUPERSEDED' };
    return lost();
  };
  await mount(form + '&from=' + id);
  await fill(guest);
  await submit();
  replies['POST '] = () => json({ ...asked, orderId: nextId });
  await submit();
  const [first, retry] = sent('POST', '');
  expect(key(retry!)).toBe(key(first!));
  expect(retry!.body).toBe(first!.body);
  expect(location.search).toBe('?partner=' + nextId);
});

test('a refused request reads the earlier order again before the next try', async () => {
  current = quoted;
  replies['POST '] = () => {
    current = waiting;
    return json(
      { code: 'ORDER_ALREADY_BOOKING', message: 'Already being booked.' },
      409,
    );
  };
  await mount(form + '&from=' + id);
  await fill(guest);
  await submit();
  await submit();
  expect(sent('POST', '')).toHaveLength(1);
  expect(location.pathname + location.search).toBe(page);
});

test('a dial code typed by hand comes back as typed', async () => {
  replies['POST '] = () => json(asked);
  await mount(form);
  await fill({ ...guest, 'phone.dialCode': 'other' });
  await fill({ 'phone.dialCode': '+247', 'phone.number': '62312' });
  await submit();
  await act(async () => navigate(form));
  expect(field('phone.dialCode').value).toBe('+247');
  await submit();
  expect(sent('POST', '').map((init) => body(init).guest.phone)).toEqual([
    '+24762312',
    '+24762312',
  ]);
});

test('another customer never sees the last guest’s details', async () => {
  replies['POST '] = () => json(asked);
  await mount(form);
  await fill(guest);
  await submit();
  await act(async () =>
    portalSession.signIn({
      accessToken: 'token-other',
      expiresInSeconds: 3600,
      customerId: 'guest-other',
      role: 'CUSTOMER',
    }),
  );
  await act(async () => navigate(form));
  expect(field('email').value).toBe('');
});

// --- paying the owner ---

test('paying needs the terms accepted, then opens the hotel’s own page', async () => {
  current = quoted;
  replies['POST /' + id + '/payment'] = () =>
    json({ paymentUrl: 'https://www.sandbox.paypal.com/checkoutnow?token=1' });
  await mount(page);
  await click('Continue to payment');
  expect(alert()).toContain('Tick the box');
  expect(document.activeElement).toBe(host.querySelector('[type=checkbox]'));
  expect(sent('POST', '/' + id + '/payment')).toHaveLength(0);

  await act(async () =>
    host.querySelector<HTMLInputElement>('[type=checkbox]')!.click(),
  );
  await click('Continue to payment');
  expect(leavePortal).toHaveBeenCalledExactlyOnceWith(
    'https://www.sandbox.paypal.com/checkoutnow?token=1',
  );
});

test('a second open payment page needs a clear yes to this exact separate stay', async () => {
  current = quoted;
  replies['POST /' + id + '/payment'] = (request) =>
    (request as { amountMinor?: number }).amountMinor
      ? json({ paymentUrl: 'https://checkout.stripe.com/c/pay/cs_1' })
      : json({ code: 'SEPARATE_STAY_UNCONFIRMED', message: 'Confirm.' }, 409);
  const accept = () =>
    act(async () =>
      host.querySelector<HTMLInputElement>('[type=checkbox]')!.click(),
    );
  const separate = () =>
    host.querySelector<HTMLInputElement>('[name=separateStay]');
  await mount(page);
  await accept();
  expect(separate()).toBeNull();
  await click('Continue to payment');
  expect(separate()!.checked).toBe(false);
  expect(document.activeElement).toBe(separate());
  expect(text()!.replace(/\s/g, ' ')).toContain(
    'separate stay and will pay Hanoi Lotus Hotel USD 360.00',
  );
  // The other stay may already be cancelled, so the page must not claim that both go ahead.
  expect(text()).toContain('may still go through or be waiting for a refund');
  expect(text()).not.toContain('both stays');
  await click('Continue to payment');
  expect(alert()).toContain('Tick the box to confirm this separate stay');
  expect(sent('POST', '/' + id + '/payment')).toHaveLength(1);

  // Leaving the page forgets the answer, so it is asked again.
  await act(async () => separate()!.click());
  await act(async () => navigate(form));
  await act(async () => navigate(page));
  expect(separate()).toBeNull();
  await accept();
  await click('Continue to payment');
  expect(leavePortal).not.toHaveBeenCalled();

  await act(async () => separate()!.click());
  await click('Continue to payment');
  expect(body(sent('POST', '/' + id + '/payment').at(-1))).toEqual({
    squadCode: 'SQUAD-9',
    amountMinor: 36000,
    currency: 'USD',
  });
  expect(leavePortal).toHaveBeenCalledExactlyOnceWith(
    'https://checkout.stripe.com/c/pay/cs_1',
  );
});

test('after a paid earlier order the page sends the next price with the usual consent only', async () => {
  current = {
    ...asked,
    status: 'QUOTE_REFUSED',
    failureCode: 'PREVIOUS_ORDER_PAID',
    replacesOrderId: id,
  };
  replies['POST '] = () => json({ ...asked, orderId: nextId });
  replies['GET /' + nextId] = () => json({ ...quoted, orderId: nextId });
  replies['POST /' + nextId + '/payment'] = () =>
    json({ paymentUrl: 'https://www.sandbox.paypal.com/checkoutnow?token=1' });
  await mount(form + '&from=' + id);
  await fill(guest);
  await submit();
  expect(body(sent('POST', '')[0])).not.toHaveProperty('replacesOrderId');
  await act(async () =>
    host.querySelector<HTMLInputElement>('[type=checkbox]')!.click(),
  );
  await click('Continue to payment');
  expect(host.querySelector('[name=separateStay]')).toBeNull();
  expect(body(sent('POST', '/' + nextId + '/payment')[0])).toEqual({});
  expect(leavePortal).toHaveBeenCalledOnce();
});

test('a reminder goes away once the box it names is gone', async () => {
  current = quoted;
  await mount(page);
  await click('Continue to payment');
  expect(alert()).toContain('Tick the box');
  current = opened;
  await wait(10_000);
  expect(control('I’ve paid')).toBeDefined();
  expect(alert()).toBeUndefined();
});

test.each(['PREVIOUS_PAYMENT_OPEN', 'PREVIOUS_ORDER_PAID'])(
  'after %s the customer can choose to start a new request',
  async (code) => {
    current = { ...quoted, status: 'EXPIRED' };
    replies['POST '] = () => json({ code, message: 'Refused.' }, 409);
    await mount(form + '&from=' + id);
    await fill(guest);
    expect(control('Start a new request')).toBeUndefined();
    await submit();
    // jsdom does not have it.
    HTMLElement.prototype.scrollIntoView = vi.fn();
    await click('Start a new request');
    expect(document.activeElement?.id).toBe('portal-content');
    expect(location.pathname + location.search).toBe(form);
    expect(control('Start a new request')).toBeUndefined();
    expect(field('email').value).toBe(guest.email);

    replies['POST '] = () => json({ ...asked, orderId: nextId });
    await submit();
    expect(body(sent('POST', '')[1])).not.toHaveProperty('replacesOrderId');
  },
);

test('other refusals offer no new request', async () => {
  current = quoted;
  replies['POST '] = () =>
    json({ code: 'CHECKOUT_PAUSED', message: 'Paused.' }, 409);
  await mount(form + '&from=' + id);
  await fill(guest);
  await submit();
  expect(alert()).toContain('Paused');
  expect(control('Start a new request')).toBeUndefined();
});

test('a refused replacement is never sent again as a separate stay', async () => {
  current = quoted;
  replies['POST '] = () =>
    json({ code: 'PREVIOUS_PAYMENT_OPEN', message: 'Still open.' }, 409);
  await mount(form + '&from=' + id);
  await fill(guest);
  await submit();
  expect(alert()).toContain('Still open');
  await submit();
  expect(sent('POST', '').map((init) => body(init).replacesOrderId)).toEqual([
    id,
    id,
  ]);
});

test.each([
  'https://paypal.example/checkout',
  'http://checkout.stripe.com/pay',
  'https://user@checkout.stripe.com/pay',
  'javascript:alert(1)',
  'not a url',
  null,
])('the customer is never sent to %s', async (paymentUrl) => {
  current = opened;
  replies['POST /' + id + '/payment'] = () => json({ paymentUrl });
  await mount(page);
  await click('Continue to payment');
  expect(leavePortal).not.toHaveBeenCalled();
  expect(alert()).toContain('payment page could not be verified');
});

test.each([
  'https://checkout.stripe.com/c/pay/cs_1',
  'https://www.paypal.com/checkoutnow?token=1',
])('the owner’s page %s is accepted', async (paymentUrl) => {
  current = opened;
  replies['POST /' + id + '/payment'] = () => json({ paymentUrl });
  await mount(page);
  await click('Continue to payment');
  expect(leavePortal).toHaveBeenCalledExactlyOnceWith(paymentUrl);
});

test('a payment page opened in another tab leaves no hidden box to tick', async () => {
  current = quoted;
  replies['POST /' + id + '/payment'] = () =>
    json({ paymentUrl: 'https://www.paypal.com/checkoutnow?token=1' });
  await mount(page);
  current = opened;
  await wait(10_000);
  await click('Continue to payment');
  expect(leavePortal).toHaveBeenCalledOnce();
});

test('coming back from the payment page asks the hotel to check once and never offers to pay again', async () => {
  current = opened;
  replies['POST /' + id + '/payment-return'] = () => json((current = waiting));
  await mount(page + '&payment=returned');
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(1);
  expect(location.search).toBe('?partner=' + id);
  expect(heading()).toBe('Checking your payment');
  expect(text()).toContain('Don’t pay again');
  expect(control('Continue to payment')).toBeUndefined();
  expect(control('Get a new price')).toBeUndefined();

  current = confirmed;
  await wait(10_000);
  expect(heading()).toBe('Booking confirmed');
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(1);
});

test('a return that can’t reach us warns against paying again and can be retried', async () => {
  replies['POST /' + id + '/payment-return'] = lost;
  await mount(page + '&payment=returned');
  expect(alert()).toContain('Don’t pay again');
  replies['POST /' + id + '/payment-return'] = () => json(waiting);
  await click('Try again');
  expect(heading()).toBe('Checking your payment');
});

test('a return is reported once, also after a reconnect and in strict mode', async () => {
  current = opened;
  replies['POST /' + id + '/payment-return'] = () => json((current = waiting));
  history.replaceState(null, '', page + '&payment=returned');
  await act(async () =>
    root.render(
      <StrictMode>
        <CommercePortal />
      </StrictMode>,
    ),
  );
  expect(heading()).toBe('Checking your payment');
  const reported = sent('POST', '/' + id + '/payment-return').length;
  await setOnline(false);
  await setOnline(true);
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(reported);
});

test('a return warns against paying again even when the first request fails', async () => {
  replies['GET /link'] = lost;
  await mount(page + '&payment=returned');
  expect(alert()).toContain('Don’t pay again');
});

test('coming back offline warns against paying again', async () => {
  vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
  await mount(page + '&payment=returned');
  expect(text()).toContain('You’re offline');
  expect(text()).toContain('Don’t pay again');
});

test('the hotel price form is never busy, so its offline message is read', async () => {
  await mount('/checkout?partner=hanoi');
  await setOnline(false);
  const offline = Array.from(host.querySelectorAll('[role="status"]')).find(
    (line) => line.textContent?.includes('offline'),
  );
  expect(offline).toBeDefined();
  expect(offline?.closest('[aria-busy="true"]')).toBeNull();
  expect(
    host.querySelector('form.purchase-summary')?.hasAttribute('aria-busy'),
  ).toBe(false);
});

test('going offline before the return is recorded keeps the warning', async () => {
  replies['POST /' + id + '/payment-return'] = lost;
  await mount(page + '&payment=returned');
  await setOnline(false);
  const offline = Array.from(host.querySelectorAll('[role=status]'));
  expect(offline.map((line) => line.textContent).join()).toContain(
    'Don’t pay again',
  );
});

test('returning through the cancel URL neither cancels the stay nor verifies payment automatically', async () => {
  current = opened;
  replies['POST /' + id + '/payment-return'] = () => json((current = waiting));
  // The owner receives this plain Trips URL as cancelUrl; successUrl adds payment=returned.
  await mount(page);
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(0);
  expect(sent('POST', '/' + id + '/cancellation')).toHaveLength(0);
  expect(sent('POST', '/' + id + '/payment')).toHaveLength(0);
  expect(leavePortal).not.toHaveBeenCalled();
  expect(control('Get a new price')).toBeUndefined();
  await wait(600_000);
  expect(text()).toContain('Don’t pay again');
  expect(control('Continue to payment')).toBeUndefined();
  expect(control('Get a new price')).toBeUndefined();
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(0);
  expect(sent('POST', '/' + id + '/cancellation')).toHaveLength(0);
  await click('I’ve paid');
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(1);
  expect(heading()).toBe('Checking your payment');
});

test('a stay can be cancelled as soon as its payment page was opened', async () => {
  current = opened;
  replies['POST /' + id + '/cancellation'] = () =>
    json((current = { ...waiting, cancellation: 'REQUESTED' }));
  await mount(page);
  await click('Cancel stay');
  expect(text()).toContain('Don’t pay on a payment page that is still open');
  await click('Yes, cancel it');
  expect(text()).toContain('Waiting for the hotel to answer');
  expect(control('I’ve paid')).toBeUndefined();
  expect(control('Continue to payment')).toBeUndefined();
  // The first request still counts, so there is nothing to send again.
  expect(control('Cancel stay')).toBeUndefined();
});

test.each([quoted, { ...quoted, status: 'EXPIRED' }])(
  '%#: a price whose payment page was never opened has nothing to cancel',
  async (order) => {
    current = order;
    await mount(page);
    expect(control('Cancel stay')).toBeUndefined();
  },
);

test('an expired quote with an open payment page can still be cancelled', async () => {
  current = { ...opened, status: 'EXPIRED' };
  replies['POST /' + id + '/cancellation'] = () =>
    json((current = { ...current, cancellation: 'REQUESTED' }));
  await mount(page);
  expect(text()).toContain('Don’t pay again');
  await click('Cancel stay');
  expect(text()).toContain('Don’t pay on a payment page that is still open');
  await click('Yes, cancel it');
  expect(text()).toContain('Waiting for the hotel to answer');
  expect(control('Cancel stay')).toBeUndefined();
  expect(sent('POST', '/' + id + '/cancellation')).toHaveLength(1);
});

test('an unopened price expires on the page and offers a new one', async () => {
  current = quoted;
  await mount(page);
  await wait(600_000);
  expect(heading()).toBe('This price expired');
  expect(control('Continue to payment')).toBeUndefined();
  expect(control('Get a new price')).toBeDefined();
});

test('a price that ends in many weeks does not expire at once', async () => {
  current = { ...quoted, expiresAt: '2027-02-14T03:00:00Z' };
  await mount(page);
  await wait(1000);
  expect(heading()).toBe('Review your price');
});

// --- what the customer is told ---

test.each([
  [
    { ...asked, status: 'QUOTE_REFUSED', failureCode: 'NOT_ENOUGH_ROOMS' },
    'No price for this stay',
    'not enough free rooms',
    true,
  ],
  [
    { ...asked, status: 'QUOTE_REFUSED', failureCode: 'SOMETHING_NEW' },
    'No price for this stay',
    'can’t offer this stay',
    true,
  ],
  [
    { ...opened, status: 'EXPIRED', paymentStatus: 'UNVERIFIED' },
    'This price expired',
    'If you paid, the hotel refunds it in full',
    false,
  ],
  [
    { ...quoted, status: 'SUPERSEDED' },
    'Replaced by a newer price',
    'Use the newer one in Partner stays',
    false,
  ],
  [
    { ...opened, status: 'PENDING_APPROVAL', paymentStatus: 'PAID' },
    'Waiting for the hotel to confirm',
    'Paid to the hotel',
    false,
  ],
  [
    {
      ...opened,
      status: 'NOT_BOOKED',
      failureCode: 'PAYMENT_NOT_COMPLETED',
    },
    'Not booked',
    'didn’t receive a payment',
    true,
  ],
  [
    {
      ...opened,
      status: 'NOT_BOOKED',
      failureCode: 'NOT_ENOUGH_ROOMS',
      paymentStatus: 'REFUND_PENDING',
      refundAmountMinor: 36000,
    },
    'Not booked',
    'The hotel is refunding USD 360.00',
    true,
  ],
  [
    {
      ...confirmed,
      status: 'CANCELLED',
      cancelledBy: 'RECEPTIONIST',
      cancellationReason: 'Flooded',
      paymentStatus: 'REFUNDED',
      refundAmountMinor: 36000,
    },
    'Stay cancelled',
    'The hotel cancelled this stay: Flooded',
    false,
  ],
  [
    {
      ...confirmed,
      status: 'CANCELLED',
      cancelledBy: 'CUSTOMER',
      paymentStatus: 'REFUND_FAILED',
      refundAmountMinor: 36000,
    },
    'Stay cancelled',
    'couldn’t send your refund of USD 360.00. Contact the hotel',
    false,
  ],
])(
  '%#: shows the outcome and where the money is',
  async (order, title, message, canAskAgain) => {
    current = order;
    await mount(page);
    expect(heading()).toBe(title);
    expect(text()!.replace(/\s/g, ' ')).toContain(message);
    expect(Boolean(control('Get a new price'))).toBe(canAskAgain);
    expect(control('Continue to payment')).toBeUndefined();
  },
);

test.each([
  [
    { ...waiting, cancellationRefusal: 'BOOKING_NOT_FOUND' },
    'wasn’t cancelled',
  ],
  [
    { ...waiting, status: 'CANCELLED', cancelledBy: 'CUSTOMER' },
    'You cancelled this stay. The hotel is checking whether you paid',
  ],
  [
    {
      ...opened,
      status: 'NOT_BOOKED',
      failureCode: 'CANCELLED',
      paymentStatus: 'UNVERIFIED',
    },
    'You cancelled before the hotel booked this stay. If you paid, the hotel refunds it in full.',
  ],
  [{ ...asked, status: 'SUPERSEDED' }, 'You asked for another price'],
])('%#: says what became of the request', async (order, message) => {
  current = order;
  await mount(page);
  const status = host.querySelector('.partner-status')!;
  const words = Array.from(status.children, (line) => line.textContent);
  expect(words.join(' ')).toContain(message);
});

test('a pending refund updates by itself', async () => {
  current = {
    ...confirmed,
    status: 'CANCELLED',
    cancelledBy: 'CUSTOMER',
    paymentStatus: 'REFUND_PENDING',
  };
  await mount(page);
  current = { ...current, paymentStatus: 'REFUNDED' };
  await wait(10_000);
  expect(text()).toContain('The hotel refunded your payment');
});

test.each(['EXPIRED', 'SUPERSEDED', 'CANCELLED'] as const)(
  'an unresolved payment on a %s stay follows the owner refund without a reload',
  async (status) => {
    current = { ...opened, status };
    await mount(page);
    expect(text()).toContain('Don’t pay again');
    current = {
      ...current,
      paymentStatus: 'REFUND_PENDING',
      refundAmountMinor: 36000,
    };
    await wait(10_000);
    expect(text()!.replace(/\s/g, ' ')).toContain(
      'The hotel is refunding USD 360.00',
    );
    current = { ...current, paymentStatus: 'REFUNDED' };
    await wait(10_000);
    expect(text()!.replace(/\s/g, ' ')).toContain(
      'The hotel refunded USD 360.00',
    );
    const statusText = host.querySelector('.partner-status')?.textContent;
    expect(statusText).not.toContain('we’re checking');
    expect(statusText).not.toContain('before paying again');
  },
);

test('a partial refund is followed to the full amount, and a later failure still shows', async () => {
  current = {
    ...confirmed,
    status: 'CANCELLED',
    cancelledBy: 'RECEPTIONIST',
    paymentStatus: 'REFUND_PENDING',
    refundAmountMinor: 18000,
  };
  await mount(page);
  current = { ...current, paymentStatus: 'REFUNDED' };
  await wait(10_000);
  expect(text()!.replace(/\s/g, ' ')).toContain(
    'The hotel refunded USD 180.00',
  );
  current = { ...current, refundAmountMinor: 36000 };
  await wait(10_000);
  expect(text()!.replace(/\s/g, ' ')).toContain(
    'The hotel refunded USD 360.00',
  );
  const checks = sent('GET', '/' + id).length;
  await wait(59_000);
  expect(sent('GET', '/' + id)).toHaveLength(checks);

  // The hotel can still report that the bank returned the money.
  current = { ...current, paymentStatus: 'REFUND_FAILED' };
  await wait(1_000);
  expect(text()!.replace(/\s/g, ' ')).toContain(
    'The hotel couldn’t send your refund of USD 360.00',
  );
  expect(text()).not.toContain('The hotel refunded');
  expect(
    request.mock.calls.every(([, init]) => (init?.method ?? 'GET') === 'GET'),
  ).toBe(true);
});

test('an owner-confirmed refund follows a failed refund on the same stay', async () => {
  current = {
    ...confirmed,
    status: 'CANCELLED',
    cancelledBy: 'RECEPTIONIST',
    paymentStatus: 'REFUND_FAILED',
    refundAmountMinor: 36000,
  };
  await mount(page);
  expect(text()!.replace(/\s/g, ' ')).toContain(
    'The hotel couldn’t send your refund of USD 360.00',
  );
  expect(text()).toContain('The hotel cancelled this stay');
  expect(control('Cancel stay')).toBeUndefined();
  const failedChecks = sent('GET', '/' + id).length;
  const recoveryStartsAt = request.mock.calls.length;

  // The owner records a successful manual refund. The customer only reads that result.
  current = { ...current, paymentStatus: 'REFUNDED' };
  await wait(9_999);
  expect(sent('GET', '/' + id)).toHaveLength(failedChecks);
  await wait(1);
  expect(sent('GET', '/' + id)).toHaveLength(failedChecks + 1);
  expect(text()!.replace(/\s/g, ' ')).toContain(
    'The hotel refunded USD 360.00',
  );
  expect(text()).not.toContain('couldn’t send your refund');
  expect(text()).toContain('The hotel cancelled this stay');
  expect(control('Cancel stay')).toBeUndefined();
  expect(window.location.pathname + window.location.search).toBe(page);
  expect(leavePortal).not.toHaveBeenCalled();

  const settledChecks = sent('GET', '/' + id).length;
  await wait(59_999);
  expect(sent('GET', '/' + id)).toHaveLength(settledChecks);
  await wait(1);
  expect(sent('GET', '/' + id)).toHaveLength(settledChecks + 1);
  expect(
    request.mock.calls.every(([, init]) => (init?.method ?? 'GET') === 'GET'),
  ).toBe(true);
  expect(
    request.mock.calls.slice(recoveryStartsAt).map(([url]) => url),
  ).toEqual(['/api/demo/partner/' + id, '/api/demo/partner/' + id]);
});

test('an expired price is replaceable again only after its payment is fully refunded', async () => {
  current = { ...opened, status: 'EXPIRED', paymentStatus: 'UNVERIFIED' };
  await mount(page);
  expect(control('Get a new price')).toBeUndefined();
  expect(control('Cancel stay')).toBeDefined();
  for (const refund of [
    { paymentStatus: 'PAID' },
    { paymentStatus: 'REFUNDED', refundAmountMinor: null },
    { paymentStatus: 'REFUND_PENDING', refundAmountMinor: 36000 },
    { paymentStatus: 'REFUND_FAILED', refundAmountMinor: 36000 },
    { paymentStatus: 'REFUNDED', refundAmountMinor: 18000 },
  ] as const) {
    current = { ...current, ...refund };
    await wait(10_000);
    expect(control('Get a new price')).toBeUndefined();
  }
  current = { ...current, refundAmountMinor: 36000 };
  await wait(10_000);
  expect(control('Get a new price')).toBeDefined();
});

// --- cancelling ---

test('a cancellation the hotel could not match can be asked again, without reopening the question', async () => {
  current = waiting;
  replies['POST /' + id + '/cancellation'] = () =>
    json((current = { ...waiting, cancellation: 'REQUESTED' }));
  await mount(page);
  await click('Cancel stay');
  await click('Yes, cancel it');
  current = { ...waiting, cancellationRefusal: 'BOOKING_NOT_FOUND' };
  await wait(10_000);
  expect(text()).toContain('wasn’t cancelled');
  expect(text()).not.toContain('Cancel this stay?');
  expect(control('Cancel stay')).toBeDefined();
});

test('a cancellation whose reply was lost still shows its result', async () => {
  current = confirmed;
  replies['POST /' + id + '/cancellation'] = () => {
    current = { ...confirmed, status: 'CANCELLED', cancelledBy: 'CUSTOMER' };
    return lost();
  };
  await mount(page);
  await click('Cancel stay');
  await click('Yes, cancel it');
  expect(alert()).toContain('Connection interrupted');
  await wait(10_000);
  expect(heading()).toBe('Stay cancelled');
  expect(alert()).toBeUndefined();
});

test('an update that removes the focused button moves focus to the status', async () => {
  current = waiting;
  await mount(page);
  control('Cancel stay')!.focus();
  current = { ...waiting, status: 'CANCELLED', cancelledBy: 'CUSTOMER' };
  await wait(10_000);
  expect(document.activeElement).toBe(
    host.querySelector('.purchase-summary h2'),
  );
});

test('cancelling takes a second, named step with an optional reason and keeps focus', async () => {
  current = confirmed;
  replies['POST /' + id + '/cancellation'] = () =>
    json((current = { ...confirmed, cancellation: 'REQUESTED' }));
  await mount(page);
  await click('Cancel stay');
  expect(document.activeElement?.textContent).toContain('Cancel this stay?');
  await click('Keep stay');
  expect(document.activeElement).toBe(control('Cancel stay'));
  expect(sent('POST', '/' + id + '/cancellation')).toHaveLength(0);

  await click('Cancel stay');
  await act(async () => {
    host.querySelector('textarea')!.value = '  Plans changed ';
  });
  await click('Yes, cancel it');
  expect(body(sent('POST', '/' + id + '/cancellation')[0])).toEqual({
    reason: 'Plans changed',
  });
  expect(text()).toContain('Waiting for the hotel to answer');
  expect(document.activeElement).toBe(
    host.querySelector('.purchase-summary h2'),
  );
  expect(control('Cancel stay')).toBeUndefined();

  current = {
    ...confirmed,
    cancellation: 'REFUSED',
    denyReason: 'PAST_CHECKIN',
  };
  await wait(10_000);
  expect(heading()).toBe('Booking confirmed');
  expect(text()).toContain('check-in date has passed');
  expect(control('Cancel stay')).toBeUndefined();
});

// --- loading, partial, error and offline ---

test('a failed update keeps the last known order and says so until one succeeds', async () => {
  await mount(page);
  replies['GET /' + id] = lost;
  await wait(2000);
  expect(heading()).toBe('Asking the hotel for a price');
  expect(text()).toContain('Couldn’t check for updates');
  delete replies['GET /' + id];
  await wait(2000);
  expect(text()).not.toContain('Couldn’t check for updates');
});

test('offline stops checking, sends nothing and catches up on reconnect', async () => {
  current = opened;
  await mount(page);
  await setOnline(false);
  const before = request.mock.calls.length;
  await click('Continue to payment');
  await wait(30_000);
  expect(request.mock.calls).toHaveLength(before);
  expect(text()).toContain('You’re offline');
  current = confirmed;
  await setOnline(true);
  expect(heading()).toBe('Booking confirmed');
});

test('an update that was already on its way can’t undo the customer’s action', async () => {
  current = opened;
  await mount(page);
  let answer!: (response: Response) => void;
  replies['GET /' + id] = () => new Promise((resolve) => (answer = resolve));
  await wait(10_000);
  replies['POST /' + id + '/payment-return'] = () => json(waiting);
  await click('I’ve paid');
  await act(async () => answer(json(opened)));
  expect(heading()).toBe('Checking your payment');
});

test('nothing is checked while an action is running', async () => {
  current = opened;
  await mount(page);
  replies['POST /' + id + '/payment-return'] = () => new Promise(() => {});
  await click('I’ve paid');
  const before = sent('GET', '/' + id).length;
  await wait(12_000);
  expect(sent('GET', '/' + id)).toHaveLength(before);
});

test.each([page, '/trips?partner=all'])(
  '%s is refreshed when Back restores it',
  async (path) => {
    current = confirmed;
    replies['GET '] = () => json([current]);
    await mount(path);
    current = { ...confirmed, status: 'CANCELLED', cancelledBy: 'CUSTOMER' };
    await act(async () => {
      window.dispatchEvent(
        new PageTransitionEvent('pageshow', { persisted: true }),
      );
    });
    expect(text()).toContain('Stay cancelled');
  },
);

test('a settled stay whose check failed is checked again', async () => {
  current = confirmed;
  await mount(page);
  replies['GET /' + id] = lost;
  await act(async () => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
  expect(text()).toContain('Couldn’t check for updates');
  delete replies['GET /' + id];
  await wait(10_000);
  expect(text()).not.toContain('Couldn’t check for updates');
});

test('returning to the tab refreshes a settled stay', async () => {
  current = confirmed;
  await mount(page);
  current = { ...confirmed, status: 'CANCELLED', cancelledBy: 'RECEPTIONIST' };
  await act(async () => {
    document.dispatchEvent(new Event('visibilitychange'));
  });
  expect(heading()).toBe('Stay cancelled');
});

test.each([
  { ...quoted, amountMinor: -1 },
  { ...quoted, status: 'SOMETHING_NEW' },
  { ...quoted, orderId: nextId },
  { ...quoted, expiresAt: null },
  { ...confirmed, currency: 'dollars' },
  { ...asked, stay: null },
])(
  '%#: an order that can’t be verified is never shown or payable',
  async (order) => {
    current = order;
    await mount(page);
    expect(alert()).toContain('could not be verified');
    expect(control('Continue to payment')).toBeUndefined();
    expect(control('Try again')).toBeDefined();
  },
);

test('Partner stays lists each stay, and one unreadable stay doesn’t hide the others', async () => {
  replies['GET '] = () =>
    json([
      confirmed,
      { ...asked, orderId: nextId },
      {
        ...quoted,
        orderId: '019af234-5100-7000-8d00-000000000003',
        amountMinor: 'free',
      },
    ]);
  await mount('/trips?partner=all');
  const rows = Array.from(host.querySelectorAll('.partner-row'));
  expect(rows).toHaveLength(2);
  expect(rows[0]!.textContent).toContain('Booking confirmed');
  expect(rows[1]!.textContent).toContain('Asking the hotel for a price');
  expect(rows[0]!.getAttribute('href')).not.toBe(rows[1]!.getAttribute('href'));
  expect(text()).toContain('1 stay couldn’t be shown');
});

test.each([
  confirmed,
  asked,
  { ...quoted, amountMinor: 'free' },
  { ...asked, orderId: id.toUpperCase() },
  { ...quoted, orderId: id.replace('af', 'AF'), amountMinor: 'free' },
])(
  'Partner stays hides repeated or conflicting entries for the same order',
  async (duplicate) => {
    replies['GET '] = () =>
      json([confirmed, duplicate, { ...asked, orderId: nextId }]);
    await mount('/trips?partner=all');
    const rows = Array.from(host.querySelectorAll('.partner-row'));
    expect(rows).toHaveLength(1);
    expect(rows[0]!.getAttribute('href')).toContain(nextId);
    expect(text()).toContain('1 stay couldn’t be shown');
  },
);

test.each([id.toUpperCase(), id.replace('af', 'AF')])(
  'Partner stays normalizes a singleton UUID %s and its detail link',
  async (variant) => {
    replies['GET '] = () =>
      json([
        { ...confirmed, orderId: variant },
        { ...asked, orderId: nextId },
      ]);
    current = confirmed;
    await mount('/trips?partner=all');
    const rows = Array.from(host.querySelectorAll('.partner-row'));
    expect(rows).toHaveLength(2);
    expect(rows[0]!.getAttribute('href')).toBe(page);
    expect(rows[1]!.getAttribute('href')).toBe('/trips?partner=' + nextId);
    expect(text()).not.toContain("couldn't be shown");
    await act(async () => navigate(rows[0]!.getAttribute('href')!));
    expect(heading()).toBe('Booking confirmed');
    expect(sent('GET', '/' + id)).toHaveLength(1);
    expect(sent('GET', '/' + variant)).toHaveLength(0);
    expect(
      request.mock.calls.every(
        ([, init]) => !init.method || init.method === 'GET',
      ),
    ).toBe(true);
  },
);

test.each([id.toUpperCase(), id.replace('af', 'AF')])(
  'cold partner detail accepts UUID spelling %s with a canonical owned reply',
  async (variant) => {
    current = confirmed;
    await mount('/trips?partner=' + variant);
    expect(heading()).toBe('Booking confirmed');
    expect(sent('GET', '/' + id)).toHaveLength(1);
    expect(sent('GET', '/' + variant)).toHaveLength(0);
    expect(
      request.mock.calls.every(
        ([, init]) => !init.method || init.method === 'GET',
      ),
    ).toBe(true);
  },
);

test.each([id.toUpperCase(), id.replace('af', 'AF')])(
  'pasted noncanonical payment-return link %s reads the opened stay only',
  async (variant) => {
    current = opened;
    replies['POST /' + id + '/payment-return'] = () =>
      json((current = waiting));
    await mount('/trips?partner=' + variant + '&payment=returned');
    expect(sent('GET', '/' + id)).toHaveLength(1);
    expect(heading()).toBe('Review your price');
    await setOnline(false);
    await setOnline(true);
    expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(0);
    expect(
      request.mock.calls.every(
        ([, init]) => !init.method || init.method === 'GET',
      ),
    ).toBe(true);
    expect(leavePortal).not.toHaveBeenCalled();
  },
);

test('canonical registered payment-return still reports the same opened stay once', async () => {
  current = opened;
  replies['POST /' + id + '/payment-return'] = () => json((current = waiting));
  await mount(page + '&payment=returned');
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(1);
  expect(heading()).toBe('Checking your payment');
  expect(location.pathname + location.search).toBe(page);
  await setOnline(false);
  await setOnline(true);
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(1);
});

test('noncanonical cold link does not inherit an unresolved canonical return intent', async () => {
  current = opened;
  replies['POST /' + id + '/payment-return'] = lost;
  await mount(page + '&payment=returned');
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(1);
  await act(async () =>
    navigate('/trips?partner=' + id.toUpperCase() + '&payment=returned'),
  );
  expect(sent('GET', '/' + id)).toHaveLength(1);
  await setOnline(false);
  await setOnline(true);
  expect(sent('POST', '/' + id + '/payment-return')).toHaveLength(1);
});

test('cold partner detail normalizes only the same UUID in the read reply', async () => {
  current = {
    ...confirmed,
    orderId: id.toUpperCase(),
    pmsBookingId: 'PMS-Owner-Ref',
  };
  await mount(page);
  expect(heading()).toBe('Booking confirmed');
  expect(text()).toContain('Order · ' + id);
  expect(text()).toContain('Partner · PMS-Owner-Ref');
  expect(
    request.mock.calls.every(
      ([, init]) => !init.method || init.method === 'GET',
    ),
  ).toBe(true);
});

test('case-variant replacement link preserves a booked order and sends no write', async () => {
  current = confirmed;
  await mount(form + '&from=' + id.toUpperCase());
  expect(location.pathname + location.search).toBe(page);
  expect(sent('GET', '/' + id).length).toBeGreaterThan(0);
  expect(sent('GET', '/' + id.toUpperCase())).toHaveLength(0);
  expect(
    request.mock.calls.every(
      ([, init]) => !init.method || init.method === 'GET',
    ),
  ).toBe(true);
});

test('cold partner detail refuses a different UUID with case variation', async () => {
  current = { ...quoted, orderId: nextId.toUpperCase() };
  await mount('/trips?partner=' + id.toUpperCase());
  expect(sent('GET', '/' + id)).toHaveLength(1);
  expect(alert()).toContain('could not be verified');
  expect(control('Continue to payment')).toBeUndefined();
  expect(
    request.mock.calls.every(
      ([, init]) => !init.method || init.method === 'GET',
    ),
  ).toBe(true);
});

test('Partner stays counts each ambiguous order once alongside unreadable entries', async () => {
  replies['GET '] = () =>
    json([
      confirmed,
      asked,
      { ...asked, orderId: nextId },
      { ...quoted, orderId: nextId },
      { ...quoted, orderId: 'invalid' },
    ]);
  await mount('/trips?partner=all');
  expect(host.querySelectorAll('.partner-row')).toHaveLength(0);
  expect(text()).toContain('3 stays couldn’t be shown');
});

test('Partner stays explains an empty list and recovers from a failed one', async () => {
  replies['GET '] = lost;
  await mount('/trips?partner=all');
  expect(alert()).toContain('Connection interrupted');
  expect(text()).not.toContain('No partner stays yet');
  replies['GET '] = () => json([]);
  await click('Refresh stays');
  expect(text()).toContain('No partner stays yet');
});

test('the page asks which partner answers, and recovers when it can’t find out', async () => {
  replies['GET /link'] = lost;
  await mount(form);
  expect(alert()).toContain('Connection interrupted');
  expect(host.querySelector('form')).toBeNull();
  replies['GET /link'] = () => json({ mode: 'SIMULATED' });
  await click('Try again');
  expect(host.querySelector('form')).not.toBeNull();
  expect(host.querySelector('[name=fullName]')).toBeNull();
});
