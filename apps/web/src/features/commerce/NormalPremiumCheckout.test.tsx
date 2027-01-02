// @vitest-environment jsdom
// @vitest-environment-options {"url":"https://portal.example/"}
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { PortalRoot } from '../../app/PortalRoot';
import { portalSession } from '../sign-in/session';
import { mountCard, bankCheck, type Card } from './stripeCard';

vi.mock('./stripeCard', () => ({ mountCard: vi.fn(), bankCheck: vi.fn() }));

const origin = 'https://portal.example';
const page = '/account/premium';
const id = '019af234-5100-7000-8d00-000000000002';
const other = '019af234-5100-7000-8d00-000000000003';
const key = 'roomscanner:premium:customer-a';
const standard = {
  tier: 'STANDARD',
  status: 'ACTIVE',
  startedAt: null,
  validUntil: null,
};
const active = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: '2026-12-14T02:30:00Z',
  validUntil: '2027-12-14T02:30:00Z',
};
const payment = {
  paymentId: id,
  purpose: 'PREMIUM',
  amountMinor: 10000,
  amountUsd: 100,
  currency: 'USD',
  status: 'REQUIRES_ACTION',
  cardAttemptPending: false,
};
const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
const request = vi.fn<(url: string, init: RequestInit) => Promise<Response>>();
const card = {
  token: vi.fn<Card['token']>(),
  challenge: vi.fn<Card['challenge']>(),
  destroy: vi.fn(),
};
let member: typeof standard | typeof active;
let current: typeof payment;
let answer: {
  paymentId: string;
  status: string;
  amountUsd: number;
  checkoutUrl: string;
};
let config: {
  publishableKey: string | null;
  premiumCheckoutOrigin: string | null;
};
let cardResult: string;
let locks: boolean;
let configStatus: number;
let configNetworkFailure: boolean;
let checkoutFailure: { status: number; code: string } | undefined;
let verifyFailure: { status: number; code: string } | undefined;
let beforeLock: () => void;
const json = (data: unknown, status = 200) => Response.json(data, { status });
const calls = (path: string) =>
  request.mock.calls.filter(([url]) => url === '/api/' + path);
const post = (path: string) =>
  calls(path).filter(([, init]) => init?.method === 'POST');
const noSimulator = () =>
  expect(request.mock.calls.some(([url]) => url.includes('/demo/'))).toBe(
    false,
  );
function expectNoPaymentOptionsAlert() {
  expect(host.textContent).not.toContain('Retry payment options');
  expect(
    [...host.querySelectorAll('[role="alert"]')].some((alert) =>
      alert.textContent?.includes('Payment options'),
    ),
  ).toBe(false);
}
function button(label: string) {
  const found = [...host.querySelectorAll('button')].find(
    (b) => b.textContent?.trim() === label,
  );
  if (!found) throw new Error(label + ' not found: ' + host.textContent);
  return found;
}
const click = (label: string) =>
  act(async () => {
    button(label).click();
  });
async function mount(path = page) {
  history.replaceState(null, '', path);
  await act(async () => root.render(<PortalRoot />));
}

test('announces the secure card form while Stripe is loading', async () => {
  let finish!: (value: Card) => void;
  vi.mocked(mountCard).mockReturnValueOnce(
    new Promise<Card>((resolve) => (finish = resolve)),
  );
  await mount();
  await click('Buy Premium');
  const status = host.querySelector('fieldset.card-form [role="status"]');
  expect(status?.textContent).toBe('Loading secure card form…');
  expect(status?.closest('[aria-busy="true"]')).toBeNull();
  await act(async () => finish(card));
});
async function reload() {
  const href = location.pathname + location.search;
  await act(async () => root.unmount());
  root = createRoot(host);
  await mount(href);
}

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-12-14T03:00:00Z'));
  vi.stubGlobal('navigator', {
    onLine: true,
    locks: {
      request: async (
        _name: string,
        _options: unknown,
        fn: (lock: object | null) => Promise<void>,
      ) => {
        beforeLock();
        return fn(locks ? {} : null);
      },
    },
  });
  vi.stubGlobal('fetch', request);
  document.body.append(host);
  root = createRoot(host);
  member = standard;
  current = { ...payment };
  config = { publishableKey: 'pk_test_room', premiumCheckoutOrigin: origin };
  answer = {
    paymentId: id,
    status: 'REQUIRES_ACTION',
    amountUsd: 100,
    checkoutUrl: origin + page + '?paymentId=' + id,
  };
  cardResult = 'REQUIRES_ACTION';
  locks = true;
  configStatus = 200;
  configNetworkFailure = false;
  checkoutFailure = undefined;
  verifyFailure = undefined;
  beforeLock = () => {};
  portalSession.signIn({
    accessToken: 'synthetic',
    expiresInSeconds: 3600,
    customerId: 'customer-a',
    role: 'CUSTOMER',
  });
  card.token.mockReset().mockResolvedValue('ctoken_fixture');
  card.challenge.mockReset().mockResolvedValue();
  card.destroy.mockReset();
  vi.mocked(mountCard).mockReset().mockResolvedValue(card);
  vi.mocked(bankCheck).mockReset().mockResolvedValue();
  request.mockReset().mockImplementation(async (url) => {
    if (url === '/api/memberships/me') return json(member);
    if (url === '/api/payments/config') {
      if (configNetworkFailure) throw new TypeError('synthetic config outage');
      return json(config, configStatus);
    }
    if (url === '/api/memberships/premium/checkout') {
      if (checkoutFailure) return json(checkoutFailure, checkoutFailure.status);
      return json(answer, 201);
    }
    if (url === '/api/payments/' + id) return json(current);
    if (url === '/api/payments/' + id + '/card') {
      current = {
        ...current,
        status: cardResult,
        cardAttemptPending: cardResult === 'REQUIRES_ACTION',
      };
      return json({ status: cardResult });
    }
    if (url === '/api/payments/' + id + '/next-action') return json({});
    if (url === '/api/payments/' + id + '/verify') {
      if (verifyFailure) return json(verifyFailure, verifyFailure.status);
      return json({ status: current.status });
    }
    return json({ code: 'UNAVAILABLE' }, 503);
  });
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  portalSession.signOut();
  localStorage.removeItem(key);
  localStorage.removeItem(key + ':payment');
  sessionStorage.clear();
  history.replaceState(null, '', '/');
  vi.useRealTimers();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});

test('the normal HTTPS portal sends one sandbox card and waits for verified membership after reload', async () => {
  expect(location.origin).toBe(origin);
  await mount();
  await click('Buy Premium');
  expect(location.pathname + location.search).toBe(page + '?paymentId=' + id);
  expect(localStorage.getItem(key + ':payment')).toBe(id);
  expect(post('memberships/premium/checkout')).toHaveLength(1);
  expect(host.textContent).toContain('Pay USD 100');
  await click('Pay USD 100');
  expect(post('payments/' + id + '/card')).toHaveLength(1);
  expect(host.textContent).not.toContain('Premium is active');
  expect(host.textContent).not.toContain('Pay USD 100');
  await reload();
  expect(post('memberships/premium/checkout')).toHaveLength(1);
  expect(post('payments/' + id + '/card')).toHaveLength(1);
  expect(host.textContent).not.toContain('Premium is active');
  member = active;
  await click('Check membership status');
  expect(host.textContent).toContain('Premium is active');
  expect(location.search).toBe('');
  expect(localStorage.getItem(key)).toBeNull();
  noSimulator();
});

test.each([
  { publishableKey: 'pk_test_room', premiumCheckoutOrigin: null },
  { publishableKey: null, premiumCheckoutOrigin: origin },
  { publishableKey: 'pk_live_fake', premiumCheckoutOrigin: origin },
  { publishableKey: 'pk_test_', premiumCheckoutOrigin: origin },
  {
    publishableKey: 'pk_test_room',
    premiumCheckoutOrigin: 'https://other.example',
  },
])(
  'normal checkout stays off with unusable payment configuration %o',
  async (value) => {
    config = value;
    await mount();
    expect(host.textContent).not.toContain('Buy Premium');
    expect(host.textContent).toContain('Checkout is currently unavailable.');
    expectNoPaymentOptionsAlert();
    expect(post('memberships/premium/checkout')).toHaveLength(0);
    noSimulator();
  },
);

test.each([
  { account: standard, status: 404 },
  { account: active, status: 404 },
  { account: active, status: 200 },
])(
  'an intentionally off configuration is quiet for $account.tier with HTTP $status',
  async ({ account, status }) => {
    member = account;
    configStatus = status;
    config = { publishableKey: 'pk_test_room', premiumCheckoutOrigin: null };
    await mount();
    expect(host.textContent).toContain(
      account.tier === 'STANDARD'
        ? 'Checkout is currently unavailable.'
        : 'Premium is active',
    );
    expectNoPaymentOptionsAlert();
    expect(host.textContent).not.toContain('Buy Premium');
    expect(post('memberships/premium/checkout')).toHaveLength(0);
    expect(post('payments/' + id + '/card')).toHaveLength(0);
    noSimulator();
  },
);

test.each([503, 'network'])(
  'an explicit config retry after %s restores checkout without submitting anything',
  async (failure) => {
    configStatus = typeof failure === 'number' ? failure : 200;
    configNetworkFailure = failure === 'network';
    await mount();
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(
      'Payment options',
    );
    expect(host.textContent).not.toContain('Buy Premium');
    expect(button('Retry payment options').disabled).toBe(false);
    expect(post('memberships/premium/checkout')).toHaveLength(0);
    expect(localStorage.getItem(key)).toBeNull();

    configStatus = 200;
    configNetworkFailure = false;
    config = { publishableKey: 'pk_test_room', premiumCheckoutOrigin: origin };
    await click('Retry payment options');
    expect(calls('payments/config')).toHaveLength(2);
    expectNoPaymentOptionsAlert();
    expect(button('Buy Premium').disabled).toBe(false);
    expect(post('memberships/premium/checkout')).toHaveLength(0);
    expect(post('payments/' + id + '/card')).toHaveLength(0);
    await click('Buy Premium');
    expect(post('memberships/premium/checkout')).toHaveLength(1);
    expect(post('payments/' + id + '/card')).toHaveLength(0);
    noSimulator();
  },
);

test('a retry that finds checkout intentionally off removes the outage alert', async () => {
  configStatus = 503;
  await mount();
  expect(button('Retry payment options').disabled).toBe(false);

  configStatus = 200;
  config = { publishableKey: 'pk_test_room', premiumCheckoutOrigin: null };
  await click('Retry payment options');
  expect(calls('payments/config')).toHaveLength(2);
  expect(host.textContent).toContain('Checkout is currently unavailable.');
  expect(host.textContent).not.toContain('Buy Premium');
  expectNoPaymentOptionsAlert();
  expect(post('memberships/premium/checkout')).toHaveLength(0);
  expect(localStorage.getItem(key)).toBeNull();
});

test.each([503, 'network'])(
  'verified active Premium does not present an irrelevant purchase retry after %s',
  async (failure) => {
    member = active;
    configStatus = typeof failure === 'number' ? failure : 200;
    configNetworkFailure = failure === 'network';
    await mount();
    expect(host.textContent).toContain('Premium is active');
    expectNoPaymentOptionsAlert();
    expect(host.textContent).not.toContain('Buy Premium');
    expect(post('memberships/premium/checkout')).toHaveLength(0);
    expect(post('payments/' + id + '/card')).toHaveLength(0);
  },
);

test.each([
  page + '?paymentId=' + id,
  'https://other.example' + page + '?paymentId=' + id,
  origin + page + '?paymentId=' + other,
  origin + '/different?paymentId=' + id,
])(
  'an invalid or mismatched checkout link keeps the original attempt %s',
  async (checkoutUrl) => {
    answer.checkoutUrl = checkoutUrl;
    await mount();
    await click('Buy Premium');
    expect(location.search).toBe('');
    const saved = localStorage.getItem(key);
    expect(saved).toBeTruthy();
    expect(localStorage.getItem(key + ':payment')).toBeNull();
    expect(host.textContent).toContain('Recover original checkout');
    answer.checkoutUrl = origin + page + '?paymentId=' + id;
    await click('Recover original checkout');
    const requests = post('memberships/premium/checkout');
    expect(requests).toHaveLength(2);
    expect(
      requests.map(([, init]) =>
        new Headers(init.headers).get('Idempotency-Key'),
      ),
    ).toEqual([saved, saved]);
    expect(location.search).toBe('?paymentId=' + id);
    noSimulator();
  },
);

test('a foreign return URL cannot open payment details or buy or simulate', async () => {
  localStorage.setItem(key, 'own-attempt');
  localStorage.setItem(key + ':payment', id);
  await mount(page + '?paymentId=' + other);
  expect(host.textContent).toContain(
    'This Premium payment could not be verified',
  );
  expect(host.textContent).not.toContain('Pay USD 100');
  expect(host.textContent).not.toContain('Buy Premium');
  expect(calls('payments/' + other)).toHaveLength(0);
  expect(post('memberships/premium/checkout')).toHaveLength(0);
  noSimulator();
});

test('a denied Web Lock cannot submit a second checkout', async () => {
  await mount();
  locks = false;
  await click('Buy Premium');
  expect(post('memberships/premium/checkout')).toHaveLength(0);
  noSimulator();
});

test('an unavailable checkout response holds the original idempotency key for explicit recovery', async () => {
  checkoutFailure = { status: 503, code: 'SERVICE_UNAVAILABLE' };
  await mount();
  await click('Buy Premium');
  const saved = localStorage.getItem(key);
  expect(saved).toBeTruthy();
  expect(post('memberships/premium/checkout')).toHaveLength(1);
  expect(host.textContent).toContain('Recover original checkout');

  checkoutFailure = undefined;
  await click('Recover original checkout');
  expect(post('memberships/premium/checkout')).toHaveLength(2);
  expect(localStorage.getItem(key)).toBe(saved);
  expect(post('payments/' + id + '/card')).toHaveLength(0);
  noSimulator();
});

test('a known checkout decline releases the attempt without showing a card', async () => {
  checkoutFailure = { status: 402, code: 'PAYMENT_FAILED' };
  await mount();
  await click('Buy Premium');
  expect(host.textContent).toContain('payment was declined');
  expect(localStorage.getItem(key)).toBeNull();
  expect(host.textContent).not.toContain('Pay USD 100');
  expect(post('memberships/premium/checkout')).toHaveLength(1);
  expect(post('payments/' + id + '/card')).toHaveLength(0);
  noSimulator();
});

test('a changed attempt under the checkout lock cannot be replaced', async () => {
  await mount();
  beforeLock = () => localStorage.setItem(key, 'other-tab-attempt');
  await click('Buy Premium');
  expect(localStorage.getItem(key)).toBe('other-tab-attempt');
  expect(post('memberships/premium/checkout')).toHaveLength(0);
  expect(post('payments/' + id + '/card')).toHaveLength(0);
  noSimulator();
});

test('a failed checkout lock leaves payment paused without submission', async () => {
  await mount();
  beforeLock = () => {
    throw new Error('Lock temporarily unavailable');
  };
  await click('Buy Premium');
  expect(host.textContent).toContain('Checkout is paused');
  expect(post('memberships/premium/checkout')).toHaveLength(0);
  expect(post('payments/' + id + '/card')).toHaveLength(0);
  noSimulator();
});

test('a terminal declined card leaves membership Standard and permits a new attempt only after reading it', async () => {
  await mount();
  await click('Buy Premium');
  const previous = localStorage.getItem(key);
  cardResult = 'FAILED';
  await click('Pay USD 100');
  expect(host.textContent).toContain('payment was declined');
  expect(host.textContent).not.toContain('Premium is active');
  expect(localStorage.getItem(key)).toBeNull();
  expect(post('payments/' + id + '/card')).toHaveLength(1);
  expect(button('Buy Premium').disabled).toBe(false);
  await click('Buy Premium');
  const requests = post('memberships/premium/checkout');
  expect(requests).toHaveLength(2);
  expect(new Headers(requests[1]![1].headers).get('Idempotency-Key')).not.toBe(
    previous,
  );
  noSimulator();
});

test('losing payment config keeps owner-bound pending verification but offers no new card', async () => {
  await mount();
  await click('Buy Premium');
  await click('Pay USD 100');
  const prior = localStorage.getItem(key);
  configStatus = 503;
  await reload();
  expect(host.textContent).not.toContain('Pay USD 100');
  expect(host.textContent).not.toContain('Buy Premium');
  expect(button('Retry payment options').disabled).toBe(false);
  const before = post('payments/' + id + '/verify').length;
  verifyFailure = { status: 503, code: 'PAYMENT_UNVERIFIED' };
  await click('Check membership status');
  expect(post('payments/' + id + '/verify')).toHaveLength(before + 1);
  expect(localStorage.getItem(key)).toBe(prior);
  verifyFailure = undefined;
  configStatus = 200;
  config = { publishableKey: 'pk_test_room', premiumCheckoutOrigin: origin };
  await click('Retry payment options');
  expect(button('Buy Premium').disabled).toBe(true);
  expect(host.textContent).not.toContain('Pay USD 100');
  await click('Check membership status');
  expect(post('payments/' + id + '/verify')).toHaveLength(before + 2);
  expect(post('payments/' + id + '/card')).toHaveLength(1);
  expect(post('memberships/premium/checkout')).toHaveLength(1);
  expect(localStorage.getItem(key)).toBe(prior);
  noSimulator();
});

test.each([
  { purpose: 'BOOKING' },
  { amountMinor: 9999 },
  { currency: 'KRW' },
  { paymentId: other },
])(
  'an inconsistent stored payment never shows the normal card %o',
  async (wrong) => {
    await mount();
    current = { ...payment, ...wrong };
    await click('Buy Premium');
    expect(host.textContent).toContain(
      'This Premium payment could not be verified',
    );
    expect(host.textContent).not.toContain('Pay USD 100');
    expect(post('payments/' + id + '/card')).toHaveLength(0);
    expect(post('payments/' + id + '/verify')).toHaveLength(0);
    noSimulator();
  },
);

test.each([200, 404])(
  'a known payment can be revisited from membership without starting while config is off (%i)',
  async (status) => {
    configStatus = status;
    config = { publishableKey: null, premiumCheckoutOrigin: null };
    localStorage.setItem(key, 'known-attempt');
    localStorage.setItem(key + ':payment', id);
    current = { ...payment, cardAttemptPending: true };
    await mount();
    const link = host.querySelector<HTMLAnchorElement>(
      'a[href="' + page + '?paymentId=' + id + '"]',
    );
    expect(link?.textContent).toContain('Check original payment');
    expectNoPaymentOptionsAlert();
    await act(async () => link!.click());
    expect(location.search).toBe('?paymentId=' + id);
    expect(host.textContent).not.toContain('Pay USD 100');
    expectNoPaymentOptionsAlert();
    const before = post('payments/' + id + '/verify').length;
    await click('Check membership status');
    expect(post('payments/' + id + '/verify')).toHaveLength(before + 1);
    expect(localStorage.getItem(key)).toBe('known-attempt');
    expect(post('memberships/premium/checkout')).toHaveLength(0);
    expect(post('payments/' + id + '/card')).toHaveLength(0);
    noSimulator();
  },
);

test('a config change before a new checkout prevents every payment POST', async () => {
  await mount();
  expect(calls('payments/config')).toHaveLength(1);
  config = { publishableKey: null, premiumCheckoutOrigin: null };
  await click('Buy Premium');
  expect(calls('payments/config').length).toBeGreaterThan(1);
  expect(post('memberships/premium/checkout')).toHaveLength(0);
  expect(post('payments/' + id + '/card')).toHaveLength(0);
  expect(localStorage.getItem(key)).toBeNull();
  expect(host.textContent).not.toContain('Buy Premium');
  noSimulator();
});

test('a bound recovery link cannot open a changed saved payment', async () => {
  config = { publishableKey: null, premiumCheckoutOrigin: null };
  localStorage.setItem(key, 'known-attempt');
  localStorage.setItem(key + ':payment', id);
  await mount();
  const link = host.querySelector<HTMLAnchorElement>(
    'a[href="' + page + '?paymentId=' + id + '"]',
  );
  expect(link).toBeTruthy();
  localStorage.setItem(key + ':payment', other);
  await act(async () => link!.click());
  expect(location.search).toBe('');
  expect(calls('payments/' + id)).toHaveLength(0);
  expect(calls('payments/' + other)).toHaveLength(0);
  expect(post('memberships/premium/checkout')).toHaveLength(0);
  expect(localStorage.getItem(key + ':payment')).toBe(other);
  noSimulator();
});

test.each(['off', 'retry'] as const)(
  'saved checkout without an ID needs available config and explicit same-key retry (%s)',
  async (mode) => {
    const saved = 'known-attempt';
    localStorage.setItem(key, saved);
    config = { publishableKey: null, premiumCheckoutOrigin: null };
    configStatus = mode === 'off' ? 200 : 503;
    await mount();
    expect(host.textContent).toContain('Standard membership');
    expect(host.textContent).not.toContain('Check original payment');
    expect(host.textContent).not.toContain('Recover original checkout');
    expect(post('memberships/premium/checkout')).toHaveLength(0);
    expect(localStorage.getItem(key)).toBe(saved);
    if (mode === 'retry') {
      configStatus = 200;
      config = {
        publishableKey: 'pk_test_room',
        premiumCheckoutOrigin: origin,
      };
      await click('Retry payment options');
      expect(post('memberships/premium/checkout')).toHaveLength(0);
      await click('Recover original checkout');
      const submitted = post('memberships/premium/checkout');
      expect(submitted).toHaveLength(1);
      expect(new Headers(submitted[0]![1].headers).get('Idempotency-Key')).toBe(
        saved,
      );
      expect(location.search).toBe('?paymentId=' + id);
    }
    expect(localStorage.getItem(key)).toBe(saved);
    expect(post('payments/' + id + '/card')).toHaveLength(0);
    noSimulator();
  },
);
