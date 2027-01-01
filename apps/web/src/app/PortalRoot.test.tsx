// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import {
  portalSession,
  sessionHint,
  sessionHintKey,
} from '../features/sign-in/session';
import { ssoReturnKey } from '../features/sso/GoogleSignIn';
import { browserHref, navigate } from './navigation';
import { availablePages } from './CustomerPortal';
import { PortalRoot } from './PortalRoot';

// Fixture transport only: no Identity service, gateway or live session is involved.
const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
const send = vi.fn<typeof fetch>();

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', send);
  send.mockImplementation(async (input) =>
    String(input) === '/api/auth/sessions'
      ? Response.json({
          accessToken: '<SYNTHETIC_JWE>',
          tokenType: 'Bearer',
          expiresInSeconds: 900,
          customer: { customerId: 'c-1', role: 'CUSTOMER', email: null },
        })
      : new Response(null, { status: 503 }),
  );
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  portalSession.signOut();
  sessionStorage.removeItem(ssoReturnKey);
  history.replaceState(null, '', '/');
  send.mockReset();
  vi.unstubAllEnvs();
  localStorage.removeItem('roomscanner:premium:a');
  localStorage.removeItem('roomscanner:return');
  vi.unstubAllGlobals();
});

/** A page load by a customer who signed in before: the session is not checked yet. */
function returningTo(href: string) {
  sessionHint.remember();
  portalSession.setStatus('checking');
  history.replaceState(null, '', href);
}

test.each([
  '/trips',
  '/account',
  '/trips?source=inbox#latest',
  '/trips/019af234-5100-7000-8d00-000000000002',
])(
  'registration round trip retains the protected destination %s',
  async (target) => {
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query.includes('reduced-motion'),
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    }));
    history.replaceState(null, '', target);
    await act(async () => root.render(<PortalRoot />));
    const query = '?' + new URLSearchParams({ returnTo: target });
    const switchForm = () =>
      host.querySelector<HTMLAnchorElement>('.auth__switch a')!;
    expect(switchForm().getAttribute('href')).toBe('/register' + query);
    await act(async () => switchForm().click());
    expect(browserHref()).toBe('/register' + query);
    expect(switchForm().getAttribute('href')).toBe('/sign-in' + query);
    await act(async () => switchForm().click());
    expect(browserHref()).toBe('/sign-in' + query);
    expect(host.querySelector('.auth__lead strong')?.textContent).toBe(
      target === '/account'
        ? 'Account'
        : target.startsWith('/trips/')
          ? 'Order details'
          : 'My trips',
    );
    await signIn();
    expect(browserHref()).toBe(target);
  },
);

/** Opens an address in a build with password reset, without the card's movement. */
async function openPage(href: string) {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: query.includes('reduced-motion'),
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
  vi.stubEnv('VITE_PASSWORD_RESET', 'true');
  history.replaceState(null, '', href);
  await act(async () =>
    root.render(<PortalRoot pages={availablePages(true)} />),
  );
}
/** The link in an email opens a tab that shares only localStorage with the first one. */
async function openInNewTab(href: string) {
  await act(async () => root.unmount());
  sessionStorage.clear();
  root = createRoot(host);
  await openPage(href);
}
async function fillAndSubmit(values: Record<string, string>) {
  const form = host.querySelector<HTMLFormElement>('main form')!;
  await act(async () => {
    for (const [name, value] of Object.entries(values)) {
      const field = form.elements.namedItem(name) as HTMLInputElement;
      const type =
        field instanceof HTMLSelectElement
          ? HTMLSelectElement
          : HTMLInputElement;
      Object.getOwnPropertyDescriptor(type.prototype, 'value')!.set!.call(
        field,
        value,
      );
      field.dispatchEvent(new Event('input', { bubbles: true }));
    }
  });
  await act(async () => form.requestSubmit());
}
async function follow(text: string) {
  const link = [...host.querySelectorAll<HTMLAnchorElement>('main a')].find(
    (a) => a.textContent?.trim() === text,
  );
  expect(link, host.textContent ?? '').toBeTruthy();
  await act(async () => link!.click());
}
/** Answers the account pages; everything after sign-in keeps the shared fixture. */
function mailedAccount() {
  const others = send.getMockImplementation()!;
  send.mockImplementation(async (input, init) => {
    switch (String(input)) {
      case '/api/auth/registrations':
        return Response.json(
          { status: 'PENDING_ACTIVATION', activationEmailSent: true },
          { status: 201 },
        );
      case '/api/auth/activations':
        return Response.json({ status: 'ACTIVE' });
      case '/api/auth/password-resets':
        return new Response(null, { status: 202 });
      case '/api/auth/password-resets/confirm':
        return Response.json({});
      default:
        return others(input, init);
    }
  });
}
const orderPage = '/trips/ab004e2e-8a21-7bd0-8c15-1e33cb4d1002';
const checkoutPage =
  '/checkout?' +
  new URLSearchParams({
    cityCode: 'JP-TYO',
    checkInDate: '2099-01-12',
    checkOutDate: '2099-01-14',
    roomQuantity: '1',
    adults: '2',
    children: '0',
    providerId: 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1003',
    roomId: 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1004',
  });
async function registerFrom(target: string) {
  mailedAccount();
  await openPage(target);
  await follow('Create an account');
  await fillAndSubmit({
    email: 'synthetic_user@example.com',
    'phone.number': '912345678',
    birthday: '1999-04-02',
    password: 'Synthetic1!',
    repeatPassword: 'Synthetic1!',
    'phone.dialCode': '+84',
    countryOfResidence: 'VN',
  });
  expect(host.querySelector('main h1')?.textContent).toBe('Check your email');
}

test.each([
  [orderPage, 'Order details'],
  [checkoutPage, 'Checkout'],
  ['/inbox', 'Inbox'],
])(
  'CP-REG-S03: activation in a new tab leads back to %s',
  async (target, title) => {
    await registerFrom(target);
    await openInNewTab('/activate#token=A.synthetic');
    await press('Activate account');
    expect(host.querySelector('main')?.textContent).toContain(
      `sign in to open ${title}.`,
    );
    await follow('sign in');
    expect(host.querySelector('.auth__lead strong')?.textContent).toBe(title);
    await signIn();
    expect(browserHref()).toBe(target);
    expect(localStorage.getItem('roomscanner:return')).toBeNull();
  },
);

test('CP-REG-S03: the page that asked for the email leads back as well', async () => {
  await registerFrom(orderPage);
  await follow('sign in');
  await signIn();
  expect(browserHref()).toBe(orderPage);
});

test('CP-REG-S03: another device explains where to continue and promises nothing', async () => {
  await registerFrom(checkoutPage);
  localStorage.removeItem('roomscanner:return');
  await openInNewTab('/activate#token=A.synthetic');
  await press('Activate account');
  expect(host.textContent).toContain('Started on another device');
  expect(host.textContent).not.toContain('to open Checkout');
  await follow('sign in');
  await signIn();
  expect(browserHref()).toBe('/account');
});

test.each([orderPage, checkoutPage])(
  'CP-LOGIN: a password reset in a new tab leads back to %s',
  async (target) => {
    mailedAccount();
    await openPage(target);
    await follow('Forgot your password?');
    expect(browserHref()).toBe(
      '/forgot-password?' + new URLSearchParams({ returnTo: target }),
    );
    await fillAndSubmit({ email: 'synthetic_user@example.com' });
    await openInNewTab('/reset-password#token=A.synthetic');
    await fillAndSubmit({
      password: 'Synthetic2!',
      repeatPassword: 'Synthetic2!',
    });
    expect(host.querySelector('main h1')?.textContent).toBe('Password changed');
    await follow('sign in');
    await signIn();
    expect(browserHref()).toBe(target);
  },
);

test('CP-LOGIN: a used reset link keeps the destination for the next one', async () => {
  mailedAccount();
  await openPage(orderPage);
  await follow('Forgot your password?');
  await fillAndSubmit({ email: 'synthetic_user@example.com' });
  await openInNewTab('/reset-password');
  await follow('Get a new link');
  expect(browserHref()).toBe(
    '/forgot-password?' + new URLSearchParams({ returnTo: orderPage }),
  );
});

for (const [from, to] of [
  ['/sign-in', '/register'],
  ['/register', '/sign-in'],
]) {
  test.each([
    undefined,
    '',
    'https://example.org',
    '//example.org',
    '/unknown',
    '/register',
    '/sign-in',
  ])(`switching from ${from} to ${to} drops returnTo=%s`, async (target) => {
    const query =
      target === undefined
        ? ''
        : '?' + new URLSearchParams({ returnTo: target });
    history.replaceState(null, '', from + query);
    await act(async () => root.render(<PortalRoot />));
    expect(host.querySelector('.auth__switch a')?.getAttribute('href')).toBe(
      to,
    );
  });
}

async function signInFrom(href: string) {
  history.replaceState(null, '', href);
  await act(async () => root.render(<PortalRoot />));
  await signIn();
}

async function signIn() {
  const form = host.querySelector('form')!;
  const field = (name: string) =>
    form.elements.namedItem(name) as HTMLInputElement;
  field('email').value = 'synthetic_user@example.com';
  field('password').value = 'Synthetic1!';
  await act(async () => form.requestSubmit());
}

test('CP-LOGIN-S01: a successful sign-in returns to the protected URL with its query', async () => {
  const order =
    '/trips/ab004e2e-8a21-7bd0-8c15-1e33cb4d1002?source=inbox#receipt';
  await signInFrom('/sign-in?' + new URLSearchParams({ returnTo: order }));
  expect(location.pathname + location.search + location.hash).toBe(order);
  // Trips reads through the authenticated transport with the new token.
  const bookingCall = send.mock.calls.find(([input]) =>
    String(input).startsWith('/api/bookings'),
  );
  expect(new Headers(bookingCall?.[1]?.headers).get('Authorization')).toBe(
    'Bearer <SYNTHETIC_JWE>',
  );
});

test('CP-LOGIN-S01: a guest goes straight from a protected link to the form, then to that page', async () => {
  history.replaceState(null, '', '/');
  await act(async () => root.render(<PortalRoot />));
  const entries = history.length;
  await act(async () => navigate('/account'));
  expect(location.pathname + location.search).toBe(
    '/sign-in?returnTo=%2Faccount',
  );
  expect(document.title).toBe('Sign in · RoomScanner');
  expect(document.activeElement).toBe(
    document.getElementById('portal-content'),
  );
  // The form took the place of the protected address, so Back returns to Home.
  expect(history.length).toBe(entries + 1);
  await signIn();
  expect(location.pathname).toBe('/account');
  expect(history.length).toBe(entries + 1);
});

test('CP-LOGIN-S01: without a usable returnTo, sign-in opens Account', async () => {
  await signInFrom('/sign-in?returnTo=https%3A%2F%2Fevil.example%2F');
  expect(location.pathname).toBe('/account');
});

test('a guest can leave sign-in for Search', async () => {
  history.replaceState(null, '', '/sign-in');
  await act(async () => root.render(<PortalRoot />));
  const link = host.querySelector<HTMLAnchorElement>('main a[href="/search"]')!;
  await act(async () => link.click());
  expect(location.pathname).toBe('/search');
});

const member = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: '2020-01-01T00:00:00Z',
  validUntil: '2099-01-01T00:00:00Z',
};
const standard = {
  tier: 'STANDARD',
  status: 'ACTIVE',
  startedAt: null,
  validUntil: null,
};

const eventId = 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003';
const festival = {
  eventId,
  name: 'Festival',
  city: 'Seoul',
  country: 'KR',
  cityCode: 'KR-SEL',
  timeZone: 'Asia/Seoul',
  description: 'Spring',
  startDate: '2027-01-10',
  endDate: '2027-01-10',
};
async function openEvents(path: string, admin = false, active = true) {
  let saved = false;
  send.mockImplementation(async (input, init) => {
    const path = String(input);
    if (path === '/api/memberships/me')
      return Response.json(active ? member : standard);
    if (path === '/api/events/' + eventId + '/favorite') {
      saved = init?.method === 'PUT';
      return saved
        ? Response.json({
            favoriteId: eventId,
            eventId,
            notificationStatus: 'REQUESTED',
            notifyAt: null,
          })
        : new Response(null, { status: 204 });
    }
    if (init?.method === 'POST')
      return Response.json(festival, { status: 201 });
    if (path === '/api/events/' + eventId) return Response.json(festival);
    return Response.json({
      items:
        !saved && path === '/api/events/favorites'
          ? []
          : [{ ...festival, isLocked: false, isFavorite: saved }],
      nextCursor: null,
    });
  });
  history.replaceState(null, '', path);
  portalSession.signIn({
    ...customer('a'),
    role: admin ? 'ADMIN' : 'CUSTOMER',
  });
  await act(async () => root.render(<PortalRoot />));
}
async function press(text: string) {
  const button = Array.from(host.querySelectorAll('button')).find(
    (b) => b.textContent?.trim() === text,
  );
  expect(button, host.textContent ?? '').toBeTruthy();
  await act(async () => button!.click());
}
test('CP-EVENT-M01: navigate, save and remove using the signed-in account', async () => {
  await openEvents('/events');
  await act(async () =>
    host
      .querySelector<HTMLAnchorElement>(
        'main a[href="/events/' + eventId + '"]',
      )!
      .click(),
  );
  await press('Save to favourites');
  await press('Remove from favourites');
  expect(send.mock.calls.map(([, init]) => init?.method)).toEqual(
    expect.arrayContaining(['PUT', 'DELETE']),
  );
});
test('CP-EVENT-S01: hide unexpected full details for Standard', async () => {
  await openEvents('/events', false, false);
  expect(host.textContent).not.toContain('Festival');
  expect(send.mock.calls.some(([url]) => url === '/api/events')).toBe(true);
});
test('CP-EVENT-S01: recover an unavailable detail and read the saved flag separately', async () => {
  send
    .mockResolvedValueOnce(Response.json(member))
    .mockResolvedValueOnce(new Response(null, { status: 503 }));
  await openEvents('/events/' + eventId);
  await press('Retry');
  expect(host.textContent).toContain('Save to favourites');
});
test('CP-EVENT-S01: publish from the admin form and return to the event list', async () => {
  await openEvents('/admin/events/new', true);
  const form = host.querySelector<HTMLFormElement>('main form')!;
  for (const name of [
    'name',
    'description',
    'cityCode',
    'startDate',
    'endDate',
  ] as const) {
    (form.elements.namedItem(name) as HTMLInputElement).value = festival[name];
  }
  await act(async () => form.requestSubmit());
  expect(location.pathname, host.textContent ?? '').toBe('/admin/events');
  expect(host.textContent).toContain('Festival');
});
test('CP-EVENT-S01: an uncertain edit requires reloading before another save', async () => {
  await openEvents('/admin/events/' + eventId + '/edit', true);
  const form = host.querySelector<HTMLFormElement>('main form')!;
  (form.elements.namedItem('name') as HTMLInputElement).value = 'Changed';
  send.mockResolvedValueOnce(new Response(null, { status: 503 }));
  await act(async () => form.requestSubmit());
  expect(
    form.querySelector<HTMLButtonElement>('button[type=submit]')!.disabled,
  ).toBe(true);
  await press('Reload latest event');
  expect(host.querySelector<HTMLInputElement>('main [name=name]')?.value).toBe(
    'Festival',
  );
});
test.each([
  ['card_declined', 'The payment was declined.'],
  ['expired_card', 'Your card has expired.'],
  ['insufficient_funds', 'Your card has insufficient funds.'],
])(
  'CP-SUB-S01: recover the same attempt and show the safe cause for %s',
  async (declineCode, message) => {
    vi.stubEnv(
      'VITE_PREMIUM_SANDBOX_ORIGIN',
      'https://checkout.example.invalid',
    );
    vi.stubGlobal('navigator', {
      onLine: true,
      locks: {
        request: async (
          _: string,
          _opts: unknown,
          fn: (lock: object) => Promise<void>,
        ) => fn({}),
      },
    });
    send
      .mockResolvedValueOnce(Response.json(standard))
      .mockResolvedValueOnce(new Response(null, { status: 503 }))
      .mockResolvedValueOnce(
        Response.json(
          {
            code: 'PAYMENT_FAILED',
            declineCode,
            providerMessage: 'processor detail',
          },
          { status: 402 },
        ),
      );
    await openMembership();
    await press('Buy Premium');
    await press('Recover original checkout');
    expect(host.textContent).toContain(message);
    expect(host.textContent).not.toContain('processor detail');
    const keys = send.mock.calls
      .filter(([, init]) => init?.method === 'POST')
      .map(([, init]) => new Headers(init?.headers).get('Idempotency-Key'));
    expect(keys[0]).toBeTruthy();
    expect(keys).toEqual([keys[0], keys[0]]);
    expect(localStorage.getItem('roomscanner:premium:a')).toBeNull();
  },
);
const customer = (id: string) => ({
  accessToken: 'synthetic-' + id,
  expiresInSeconds: 900,
  customerId: id,
  role: 'CUSTOMER' as const,
});
async function openMembership() {
  history.replaceState(null, '', '/account/premium');
  portalSession.signIn(customer('a'));
  await act(async () => root.render(<PortalRoot />));
}

test('CP-SUB-S01: returning to the Premium tab reads Commerce without starting another payment', async () => {
  const visibility = vi.spyOn(document, 'visibilityState', 'get');
  try {
    send.mockResolvedValueOnce(Response.json(standard));
    await openMembership();
    visibility.mockReturnValue('hidden');
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
    expect(send).toHaveBeenCalledTimes(1);
    send.mockResolvedValueOnce(Response.json(member));
    visibility.mockReturnValue('visible');
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
    });
    expect(host.textContent).toContain('Premium valid until');
    expect(
      send.mock.calls.map(([url, init]) => [url, init?.method ?? 'GET']),
    ).toEqual([
      ['/api/memberships/me', 'GET'],
      ['/api/memberships/me', 'GET'],
    ]);
  } finally {
    visibility.mockRestore();
  }
});

test('CP-SUB-S02: a restored Premium page cannot rely on an old entitlement during an outage', async () => {
  send.mockResolvedValueOnce(Response.json(member));
  await openMembership();
  await act(async () => {
    window.dispatchEvent(
      new PageTransitionEvent('pageshow', { persisted: true }),
    );
  });
  expect(host.textContent).toContain('couldn’t load your membership');
  expect(host.textContent).not.toContain('Premium valid until');
  send.mockResolvedValueOnce(Response.json(standard));
  await press('Check membership status');
  expect(host.textContent).toContain('Standard membership');
});

test('sandbox Premium offers a retry when the signed payment configuration is unavailable', async () => {
  vi.stubEnv('VITE_STRIPE_SANDBOX_CHECKOUT', 'true');
  send.mockImplementation(async (input) =>
    String(input) === '/api/memberships/me'
      ? Response.json(standard)
      : new Response(null, { status: 503 }),
  );
  await openMembership();
  expect(send).toHaveBeenCalledWith('/api/payments/config', expect.any(Object));
  expect(host.textContent).toContain('Payment options');
  expect(host.textContent).toContain('Retry payment options');
  expect(host.textContent).not.toContain('Buy Premium');
});

test('CP-SUB-S01: reads the authenticated membership without exposing a mock payment', async () => {
  send.mockResolvedValueOnce(Response.json(standard));
  await openMembership();
  expect(send).toHaveBeenCalledWith(
    '/api/memberships/me',
    expect.objectContaining({
      cache: 'no-store',
      headers: expect.objectContaining({ Authorization: 'Bearer synthetic-a' }),
    }),
  );
  expect(host.textContent).toContain('Standard membership');
  expect(host.textContent).not.toContain('Buy Premium');
  send.mockResolvedValueOnce(Response.json(member));
  await act(async () =>
    host
      .querySelector<HTMLButtonElement>('.premium-membership button')!
      .click(),
  );
  expect(host.textContent).toContain('Premium valid until');
});

test('CP-SUB-S02: a late result cannot grant Premium after account replacement or sign-out', async () => {
  let finish!: (response: Response) => void;
  const first = new Promise<Response>((resolve) => {
    finish = resolve;
  });
  send
    .mockReturnValueOnce(first)
    .mockResolvedValueOnce(Response.json(standard));
  await openMembership();
  expect(host.textContent).toContain('Checking membership');
  await act(async () => portalSession.signIn(customer('b')));
  expect(send.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
  await act(async () => finish(Response.json(member)));
  expect(host.textContent).toContain('Standard membership');
  await act(async () => portalSession.signOut());
  expect(host.textContent).not.toContain('Standard membership');
  expect(send).toHaveBeenCalledTimes(2);
});

test('CP-EVENT-M01: a protected return keeps its query and fragment through a membership outage and retry', async () => {
  const target = '/events/favourites?city=Seoul#saved';
  await signInFrom('/sign-in?' + new URLSearchParams({ returnTo: target }));
  expect(location.pathname + location.search + location.hash).toBe(target);
  expect(host.textContent).toContain('couldn’t load your membership');
  expect(host.textContent).not.toContain('Standard membership');
  send.mockResolvedValueOnce(Response.json(member));
  await act(async () =>
    host
      .querySelector<HTMLButtonElement>('.premium-membership button')!
      .click(),
  );
  expect(host.textContent).toContain('Favourites');
  expect(location.pathname + location.search + location.hash).toBe(target);
  expect(host.textContent).not.toContain('requires active Premium');
});

test.each(['2096-02-29T12:00:00Z', '2099-04-30T23:30:00-03:00'])(
  'accepts a real local calendar date (%s)',
  async (validUntil) => {
    send.mockResolvedValueOnce(Response.json({ ...member, validUntil }));
    await openMembership();
    expect(host.textContent).toContain('Premium valid until');
  },
);
test('CP-SUB-S02: wait for the local start without granting early or retrying Commerce', async () => {
  vi.useFakeTimers();
  try {
    const now = Date.now();
    send.mockResolvedValueOnce(
      Response.json({
        ...member,
        startedAt: new Date(now + 60000).toISOString(),
        validUntil: new Date(now + 120000).toISOString(),
      }),
    );
    await openMembership();
    expect(host.querySelector('main h1')?.textContent).toBe(
      'Premium membership',
    );
    expect(host.textContent).toContain('Checking membership');
    await act(async () => {
      vi.advanceTimersByTime(59999);
    });
    expect(host.textContent).not.toContain('Premium valid until');
    await act(async () => {
      vi.advanceTimersByTime(1);
    });
    expect(host.textContent).toContain('Premium valid until');
    await act(async () => {
      vi.advanceTimersByTime(60000);
    });
    expect(host.textContent).toContain('Premium ended');
    expect(send).toHaveBeenCalledTimes(1);
  } finally {
    vi.useRealTimers();
  }
});
test.each([
  ['/inbox', 'Inbox'],
  ['/events/favourites', 'Favourites'],
])(
  'preserve the heading on %s during a membership outage',
  async (path, title) => {
    history.replaceState(null, '', path);
    portalSession.signIn(customer('a'));
    await act(async () => root.render(<PortalRoot />));
    expect(host.querySelectorAll('main h1')).toHaveLength(1);
    expect(host.querySelector('main h1')?.textContent).toBe(title);
    expect(host.textContent).toContain('couldn’t load your membership');
  },
);
test('Inbox retries only the membership check without exposing checkout', async () => {
  history.replaceState(null, '', '/inbox');
  portalSession.signIn(customer('a'));
  await act(async () => root.render(<PortalRoot />));
  expect(host.querySelector('.premium-membership')).toBeNull();
  send.mockResolvedValueOnce(Response.json(standard));
  await act(async () =>
    host.querySelector<HTMLButtonElement>('main button')!.click(),
  );
  expect(host.querySelector('main h1')?.textContent).toBe('Inbox');
  expect(host.textContent).toContain('Standard membership');
});
test.each([
  null,
  { ...member, validUntil: '2099-01-01T24:00:00Z' },
  { ...member, validUntil: '2099-01-01T23:60:00Z' },
  { ...member, validUntil: '2099-01-01T23:59:60Z' },
  { ...member, validUntil: '2099-02-29T00:00:00Z' },
  { ...member, validUntil: '2099-04-31T00:00:00Z' },
  { ...member, startedAt: '2025-02-29T00:30:00+07:00' },
  { ...member, validUntil: '2099-01-01' },
  { ...member, startedAt: null },
])('invalid membership fails closed (%j)', async (payload) => {
  send.mockResolvedValueOnce(Response.json(payload));
  await openMembership();
  expect(host.textContent).toContain('couldn’t load your membership');
});
const session = () =>
  Response.json({
    accessToken: '<SYNTHETIC_JWE>',
    tokenType: 'Bearer',
    expiresInSeconds: 900,
    customer: { customerId: 'c-1', role: 'CUSTOMER', email: null },
  });

test('CP-LOGIN-U02: restore the protected URL and retry a refused membership GET once', async () => {
  const target = '/account/premium?src=inbox#status';
  returningTo(target);
  send
    .mockResolvedValueOnce(session())
    .mockResolvedValueOnce(new Response(null, { status: 401 }))
    .mockResolvedValueOnce(session())
    .mockResolvedValueOnce(Response.json(member));
  await act(async () => root.render(<PortalRoot />));
  expect(send.mock.calls.map(([path]) => path)).toEqual([
    '/api/auth/tokens/refresh',
    '/api/memberships/me',
    '/api/auth/tokens/refresh',
    '/api/memberships/me',
  ]);
  expect(location.pathname + location.search + location.hash).toBe(target);
  expect(host.textContent).toContain('Premium valid until');
});

test('CP-LOGIN-U02: a reload checks the session, offers a retry and restores the page', async () => {
  returningTo('/account');
  let answer!: (response: Response) => void;
  send.mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        answer = resolve;
      }),
  );
  await act(async () => root.render(<PortalRoot />));
  expect(host.querySelector('main')?.textContent).toContain(
    'Checking your session',
  );
  // The address stays, because nobody knows yet whether this customer must sign in.
  expect(location.pathname).toBe('/account');
  await act(async () => answer(new Response(null, { status: 503 })));
  const retry = host.querySelector<HTMLButtonElement>('main button')!;
  expect(retry.textContent).toBe('Retry session check');

  send.mockImplementationOnce(async () => session());
  await act(async () => retry.click());
  expect(host.querySelector('main')?.textContent).toContain('My reviews');
  expect(location.pathname).toBe('/account');
});

test('CP-LOGIN-U02: a session check refused by the rate limit says how long to wait', async () => {
  returningTo('/account');
  send.mockResolvedValueOnce(
    new Response(null, { status: 429, headers: { 'Retry-After': '25' } }),
  );
  await act(async () => root.render(<PortalRoot />));
  const page = host.querySelector('main')!;
  expect(page.querySelector('[role="status"]')!.textContent).toBe(
    'Your session could not be checked. Too many attempts. Try again in 25 seconds. You can also go to Search.',
  );
  expect(location.pathname).toBe('/account');
  expect(send).toHaveBeenCalledTimes(1);

  send.mockImplementationOnce(async () => session());
  await act(async () => page.querySelector('button')!.click());
  expect(host.querySelector('main')?.textContent).toContain('My reviews');
});

test('a disabled Google callback keeps the protected destination for manual phone sign-in', async () => {
  vi.stubEnv('VITE_SSO_GOOGLE', '');
  const target = '/account?source=trips#contact';
  sessionStorage.setItem(ssoReturnKey, target);
  history.replaceState(
    null,
    '',
    '/sign-in/complete?code=fixture&state=fixture',
  );
  const entries = history.length;
  await act(async () =>
    root.render(
      <StrictMode>
        <PortalRoot />
      </StrictMode>,
    ),
  );
  expect(sessionStorage.getItem(ssoReturnKey)).toBeNull();
  expect(browserHref()).toBe(
    '/sign-in?' + new URLSearchParams({ returnTo: target }),
  );
  expect(host.querySelector('.auth__lead')?.textContent).toContain(
    'To open Account',
  );
  expect(host.querySelector('.sso__google')).toBeNull();
  const form = host.querySelector<HTMLFormElement>('main form')!;
  act(() =>
    form.querySelector<HTMLInputElement>('input[value=phone]')!.click(),
  );
  const codes = form.querySelector('select')!;
  expect(codes.querySelector('option[value="+84"]')?.textContent).toContain(
    '+84',
  );
  act(() => {
    codes.value = 'other';
    codes.dispatchEvent(new Event('change', { bubbles: true }));
  });
  const field = (name: string) =>
    form.elements.namedItem(name) as HTMLInputElement;
  field('phone.number').value = '900 000 001';
  field('password').value = 'Synthetic1!';
  await act(async () => form.requestSubmit());
  expect(document.activeElement).toBe(field('phone.dialCode'));
  expect(send).not.toHaveBeenCalled();
  field('phone.dialCode').value = '+247';
  await act(async () => form.requestSubmit());
  expect(send.mock.calls[0]?.[0]).toBe('/api/auth/sessions');
  expect(JSON.parse(String(send.mock.calls[0]?.[1]?.body))).toEqual({
    phone: { dialCode: '+247', number: '900000001' },
    password: 'Synthetic1!',
  });
  expect(send.mock.calls.some(([url]) => String(url).includes('/sso/'))).toBe(
    false,
  );
  expect(browserHref()).toBe(target);
  expect(history.length).toBe(entries);
});

function pendingResponse() {
  let resolve!: (reply: Response) => void;
  const promise = new Promise<Response>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

const googleReply = () =>
  Response.json({
    status: 'AUTHENTICATED',
    accessToken: 'synthetic-google',
    expiresInSeconds: 900,
    customer: { customerId: 'google-1', role: 'CUSTOMER', email: null },
  });

test.each([member, standard])(
  'direct sign-in with Google preserves Favourites until the $tier membership check finishes',
  async (membership) => {
    vi.stubEnv('VITE_SSO_GOOGLE', 'true');
    const target = '/events/favourites?city=Seoul#saved';
    history.replaceState(null, '', target);
    const check = pendingResponse();
    send
      .mockResolvedValueOnce(googleReply())
      .mockReturnValueOnce(check.promise);
    await act(async () =>
      root.render(
        <StrictMode>
          <PortalRoot
            pages={{ favourites: () => <h1>Private favourites</h1> }}
          />
        </StrictMode>,
      ),
    );
    expect(host.querySelector('.auth__lead')?.textContent).toContain(
      'To open Favourites',
    );
    const link = host.querySelector<HTMLAnchorElement>('main .sso__google')!;
    expect(link.getAttribute('href')).toBe(
      '/api/auth/sso/google/authorization?' +
        new URLSearchParams({ returnTo: target }),
    );
    link.addEventListener('click', (event) => event.preventDefault());
    link.click();
    expect(sessionStorage.getItem(ssoReturnKey)).toBe(target);
    expect(send).not.toHaveBeenCalled();
    await act(async () => navigate('/sign-in/complete?code=c&state=s'));
    expect(send.mock.calls.map(([path]) => path)).toEqual([
      '/api/auth/sso/google/callback?code=c&state=s',
      '/api/memberships/me',
    ]);
    expect(sessionStorage.getItem(ssoReturnKey)).toBeNull();
    expect(browserHref()).toBe(target);
    expect(host.textContent).toContain('Checking membership');
    expect(host.textContent).not.toContain('Private favourites');
    await act(async () => check.resolve(Response.json(membership)));
    expect(browserHref()).toBe(target);
    if (membership === member)
      expect(host.textContent).toContain('Private favourites');
    else {
      expect(host.textContent).toContain('requires active Premium');
      expect(host.textContent).not.toContain('Private favourites');
    }
  },
);

test('a Google reply arriving after another tab signs out cannot reopen the session', async () => {
  vi.stubEnv('VITE_SSO_GOOGLE', 'true');
  history.replaceState(null, '', '/sign-in/complete?code=c&state=s');
  const pending = pendingResponse();
  send.mockReturnValueOnce(pending.promise);
  await act(async () => root.render(<PortalRoot />));
  expect(browserHref()).toBe('/sign-in/complete');
  expect(send).toHaveBeenCalledTimes(1);
  act(() => {
    window.dispatchEvent(
      new StorageEvent('storage', {
        key: sessionHintKey,
        newValue: null,
      }),
    );
  });
  await act(async () => pending.resolve(googleReply()));
  expect(portalSession.getSession().status).toBe('signed-out');
  expect(host.textContent).toContain('This sign-in has expired');
});

test('a customer returning from Google cannot resume an admin route', async () => {
  vi.stubEnv('VITE_SSO_GOOGLE', 'true');
  sessionStorage.setItem(ssoReturnKey, '/admin/events');
  history.replaceState(null, '', '/sign-in/complete?code=c&state=s');
  send.mockResolvedValueOnce(googleReply());
  await act(async () => root.render(<PortalRoot />));
  expect(portalSession.getCustomerId()).toBe('google-1');
  expect(browserHref()).toBe('/account');
  expect(host.querySelector('a[href="/admin/events"]')).toBeNull();
});

// Both requests set the shared cookie, so the browser lock runs the session check first.
test.each([
  ['stays, and the reply is never sent', true, 'c-1', []],
  [
    'has ended, so the reply signs the customer in',
    false,
    'google-1',
    ['/api/auth/sso/google/callback?code=c&state=s'],
  ],
])(
  'CP-LOGIN-U01: back from Google, an earlier session %s',
  async (_, alive, customerId, calls) => {
    vi.stubEnv('VITE_SSO_GOOGLE', 'true');
    let turn: Promise<unknown> = Promise.resolve();
    vi.stubGlobal('navigator', {
      onLine: true,
      locks: {
        request: (_name: string, work: () => Promise<unknown>) =>
          (turn = turn.then(work)),
      },
    });
    sessionHint.remember();
    sessionStorage.setItem('roomscanner:sso-return', '/trips');
    send.mockImplementation(async (input) => {
      const path = String(input);
      if (path === '/api/auth/tokens/refresh')
        return alive ? session() : new Response(null, { status: 401 });
      if (path.startsWith('/api/auth/sso/'))
        return Response.json({
          status: 'AUTHENTICATED',
          accessToken: '<SYNTHETIC_JWE>',
          expiresInSeconds: 900,
          customer: { customerId: 'google-1', role: 'CUSTOMER', email: null },
        });
      return new Response(null, { status: 503 });
    });
    history.replaceState(null, '', '/sign-in/complete?code=c&state=s');
    await act(async () =>
      root.render(
        <StrictMode>
          <PortalRoot />
        </StrictMode>,
      ),
    );
    expect(location.pathname + location.search).toBe('/trips');
    expect(portalSession.getCustomerId()).toBe(customerId);
    const sent = send.mock.calls.map(([path]) => String(path));
    expect(sent.filter((path) => path.includes('/sso/'))).toEqual(calls);
  },
);

const signOutButton = () =>
  [...host.querySelectorAll<HTMLButtonElement>('main button')].find((item) =>
    /Sign(ing)? out/.test(item.textContent ?? ''),
  )!;

const unconfirmed = 'We could not confirm whether you signed out. Try again.';

const refusedFor = (seconds?: string) =>
  new Response(null, {
    status: 429,
    headers: seconds ? { 'Retry-After': seconds } : {},
  });
const notConfirmed = 'We could not confirm whether you signed out. ';

test.each([
  ['429 and a wait', refusedFor('42'), 'Try again in 42 seconds.'],
  ['429 alone', refusedFor(), 'Wait a minute, then try again.'],
  ['504', new Response(null, { status: 504 }), undefined],
  ['a lost response', undefined, undefined],
])(
  'CP-LOGIN-M03: sign-out with %s makes no claim about the server session',
  async (_, answer, wait) => {
    await signInFrom('/sign-in');
    const key = portalSession.getSessionKey();
    const control = signOutButton();
    control.focus();
    send.mockClear();
    if (answer) send.mockResolvedValueOnce(answer);
    else send.mockRejectedValueOnce(new TypeError('offline'));
    await act(async () => control.click());

    expect(host.querySelector('[role="alert"]')?.textContent).toBe(
      wait ? `${notConfirmed}Too many attempts. ${wait}` : unconfirmed,
    );
    expect(document.activeElement).toBe(control);
    expect(control.getAttribute('aria-disabled')).toBe('false');
    expect(location.pathname).toBe('/account');
    expect(portalSession.getSessionKey()).toBe(key);
    expect(sessionHint.exists()).toBe(true);
    expect(send.mock.calls.map(([path, init]) => [path, init?.method])).toEqual(
      [['/api/auth/sessions/current', 'DELETE']],
    );
  },
);

test.each([204, 504])(
  'CP-LOGIN-M03: a late %i for the previous account leaves the new account alone',
  async (status) => {
    await signInFrom('/sign-in');
    let finish!: (response: Response) => void;
    send.mockClear();
    send.mockReturnValueOnce(
      new Promise<Response>((resolve) => {
        finish = resolve;
      }),
    );
    await act(async () => signOutButton().click());
    expect(signOutButton().getAttribute('aria-disabled')).toBe('true');
    await act(async () => portalSession.signIn(customer('b')));
    const replacement = portalSession.getSessionKey();
    await act(async () => finish(new Response(null, { status })));

    expect(portalSession.getSessionKey()).toBe(replacement);
    expect(portalSession.getCustomerId()).toBe('b');
    expect(sessionHint.exists()).toBe(true);
    expect(location.pathname).toBe('/account');
    expect(host.querySelector('[role="alert"]')).toBeNull();
    expect(signOutButton().getAttribute('aria-disabled')).toBe('false');
    expect(
      send.mock.calls.filter(([, init]) => init?.method === 'DELETE'),
    ).toHaveLength(1);
  },
);

test('CP-LOGIN-M03: sign-out reports a failure, then returns Home as a guest', async () => {
  await signInFrom('/sign-in');
  const button = signOutButton();
  button.focus();
  await act(async () => button.click());
  expect(host.querySelector('[role="alert"]')?.textContent).toBe(unconfirmed);
  expect(document.activeElement).toBe(button);

  let answer!: (response: Response) => void;
  send.mockClear();
  send.mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        answer = resolve;
      }),
  );
  await act(async () => button.click());
  expect(button.getAttribute('aria-disabled')).toBe('true');
  expect(host.querySelector('[role="alert"]')).toBeNull();
  await act(async () => button.click());
  expect(send).toHaveBeenCalledTimes(1);
  await act(async () => answer(new Response(null, { status: 204 })));

  expect(sessionHint.exists()).toBe(false);
  expect(host.querySelector('[role="alert"]')).toBeNull();
  expect(location.pathname).toBe('/');
  expect(portalSession.getSession()).toEqual({ status: 'signed-out' });
  expect(document.activeElement).toBe(
    document.getElementById('portal-content'),
  );
  expect(host.querySelector('nav a[href="/account"]')).toBeNull();
  await act(async () =>
    host.querySelector<HTMLAnchorElement>('header a[href="/sign-in"]')!.click(),
  );
  expect(location.pathname + location.search).toBe('/sign-in');
});

test.each([
  '/trips?source=inbox#latest',
  '/register',
  '/unknown',
  '//example.org',
])(
  'registration Google link respects the validated return target %s',
  async (target) => {
    vi.stubEnv('VITE_SSO_GOOGLE', 'true');
    const valid = target.startsWith('/trips');
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query.includes('reduced-motion'),
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    }));
    const query = '?' + new URLSearchParams({ returnTo: target });
    history.replaceState(null, '', valid ? target : '/register' + query);
    await act(async () => root.render(<PortalRoot />));
    if (valid)
      await act(async () =>
        host.querySelector<HTMLAnchorElement>('.auth__switch a')!.click(),
      );
    const link = host.querySelector<HTMLAnchorElement>('main .sso__google')!;
    expect(link.textContent).toContain('Sign up with Google');
    expect(link.getAttribute('href')).toBe(
      '/api/auth/sso/google/authorization' + (valid ? query : ''),
    );
    sessionStorage.setItem(ssoReturnKey, '/inbox');
    link.addEventListener('click', (event) => event.preventDefault());
    link.click();
    expect(sessionStorage.getItem(ssoReturnKey)).toBe(valid ? target : null);
    send
      .mockResolvedValueOnce(googleReply())
      .mockResolvedValueOnce(Response.json(standard));
    await act(async () => navigate('/sign-in/complete?code=c&state=s'));
    expect(browserHref()).toBe(valid ? target : '/account');
    expect(sessionStorage.getItem(ssoReturnKey)).toBeNull();
  },
);
test('a new Google account completes registration before returning to Trips', async () => {
  vi.stubEnv('VITE_SSO_GOOGLE', 'true');
  const target = '/trips?source=inbox#latest';
  history.replaceState(
    null,
    '',
    '/register?' + new URLSearchParams({ returnTo: target }),
  );
  await act(async () => root.render(<PortalRoot />));
  const link = host.querySelector<HTMLAnchorElement>('main .sso__google')!;
  expect(link.textContent).toContain('Sign up with Google');
  link.addEventListener('click', (event) => event.preventDefault());
  link.click();
  send
    .mockResolvedValueOnce(
      Response.json({
        status: 'REGISTRATION_REQUIRED',
        registrationToken: 'sealed',
        missingFields: ['phone', 'countryOfResidence', 'birthday'],
      }),
    )
    .mockResolvedValueOnce(
      Response.json(
        {
          accessToken: 'synthetic-new',
          expiresInSeconds: 900,
          customer: { customerId: 'new-google', role: 'CUSTOMER', email: null },
        },
        { status: 201 },
      ),
    )
    .mockResolvedValueOnce(Response.json(standard));
  await act(async () => navigate('/sign-in/complete?code=c&state=s'));
  expect(send).toHaveBeenCalledTimes(1);
  const form = host.querySelector<HTMLFormElement>('main form')!;
  const field = (name: string) =>
    form.elements.namedItem(name) as HTMLInputElement | HTMLSelectElement;
  field('phone.dialCode').value = '+84';
  field('phone.number').value = '912 345 678';
  field('countryOfResidence').value = 'VN';
  field('birthday').value = '1999-04-02';
  await act(async () => form.requestSubmit());
  expect(send.mock.calls[1]).toEqual([
    '/api/auth/sso/registrations',
    expect.objectContaining({ method: 'POST' }),
  ]);
  expect(browserHref()).toBe(target);
  expect(sessionStorage.getItem(ssoReturnKey)).toBeNull();
});

test.each([true, false])(
  'offline recovery disables the button and respects current focus (still focused: %s)',
  async (stillFocused) => {
    vi.stubEnv(
      'VITE_PREMIUM_SANDBOX_ORIGIN',
      'https://checkout.example.invalid',
    );
    const browser = { onLine: true, locks: { request: vi.fn() } };
    vi.stubGlobal('navigator', browser);
    localStorage.setItem('roomscanner:premium:a', 'original');
    send.mockResolvedValueOnce(Response.json(standard));
    await openMembership();
    const recover = [...host.querySelectorAll('button')].find(
      (b) => b.textContent === 'Recover original checkout',
    )!;
    const other = host.querySelector<HTMLAnchorElement>(
      'nav a[href="/account"]',
    )!;
    recover.focus();
    expect(document.activeElement).toBe(recover);
    if (!stillFocused) other.focus();
    browser.onLine = false;
    await act(async () => {
      window.dispatchEvent(new Event('offline'));
    });
    expect(recover.isConnected).toBe(true);
    expect(recover.disabled).toBe(true);
    expect(document.activeElement).toBe(
      stillFocused ? host.querySelector('.premium-membership__status') : other,
    );
    expect(send).toHaveBeenCalledTimes(1);
  },
);

test.each([false, true])(
  'delayed return and storage refresh retain focus without a payment POST (window lost focus: %s)',
  async (windowBlurred) => {
    vi.stubEnv(
      'VITE_PREMIUM_SANDBOX_ORIGIN',
      'https://checkout.example.invalid',
    );
    vi.stubGlobal('navigator', { onLine: true, locks: { request: vi.fn() } });
    const key = 'roomscanner:premium:a';
    localStorage.setItem(key, 'original');
    const slow = pendingResponse();
    send
      .mockResolvedValueOnce(Response.json(standard))
      .mockReturnValueOnce(slow.promise)
      .mockResolvedValueOnce(Response.json(member));
    await openMembership();
    const recover = [...host.querySelectorAll('button')].find(
      (b) => b.textContent === 'Recover original checkout',
    )!;
    recover.focus();
    expect(document.activeElement).toBe(recover);
    if (windowBlurred) {
      // Switching windows fires focusout but leaves this document's active element in place.
      recover.dispatchEvent(new FocusEvent('focusout', { bubbles: true }));
      expect(document.activeElement).toBe(recover);
    }
    await act(async () => {
      window.dispatchEvent(
        new PageTransitionEvent('pageshow', { persisted: true }),
      );
      document.dispatchEvent(new Event('visibilitychange'));
    });
    expect(localStorage.getItem(key)).toBe('original');
    await act(async () => {
      window.dispatchEvent(new StorageEvent('storage', { key }));
    });
    expect(recover.isConnected).toBe(false);
    await act(async () => slow.resolve(Response.json(standard)));
    expect(host.textContent).toContain('Premium valid until');
    expect(localStorage.getItem(key)).toBeNull();
    expect(
      send.mock.calls.map(([url, init]) => [url, init?.method ?? 'GET']),
    ).toEqual(Array(3).fill(['/api/memberships/me', 'GET']));
    expect(document.activeElement).toBe(
      host.querySelector('.premium-membership__status'),
    );
  },
);

test('Event details remain available while the independent saved status loads and retries', async () => {
  let finish!: (response: Response) => void;
  send
    .mockResolvedValueOnce(Response.json(member))
    .mockResolvedValueOnce(Response.json(festival))
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve;
        }),
    );
  await openEvents('/events/' + eventId);
  expect(host.textContent).toContain('Festival');
  expect(host.textContent).toContain('Checking saved status');
  await act(async () => finish(new Response(null, { status: 503 })));
  expect(host.textContent).toContain('Spring');
  expect(host.textContent).toContain('Saved status unavailable');
  expect(host.querySelector('main button:disabled')?.textContent).toBe(
    'Favourite',
  );
  await press('Retry saved status');
  expect(host.textContent).toContain('Save to favourites');
  expect(
    send.mock.calls.filter(([url]) => url === '/api/events/' + eventId),
  ).toHaveLength(1);
  expect(
    send.mock.calls.filter(([url]) => url === '/api/events/favorites'),
  ).toHaveLength(2);
});

test.each([401, 403])(
  'saved status %i hides privileged event details',
  async (status) => {
    send
      .mockResolvedValueOnce(Response.json(member))
      .mockResolvedValueOnce(Response.json(festival))
      .mockResolvedValueOnce(new Response(null, { status }));
    if (status === 401)
      send.mockResolvedValueOnce(new Response(null, { status: 401 }));
    await openEvents('/events/' + eventId);
    expect(host.textContent).not.toContain('Festival');
    expect(host.textContent).not.toContain('Retry saved status');
    expect(host.textContent).toContain(
      status === 403 ? 'View membership' : 'Sign in',
    );
  },
);

test('missing event never asks for saved status', async () => {
  send
    .mockResolvedValueOnce(Response.json(member))
    .mockResolvedValueOnce(new Response(null, { status: 404 }));
  await openEvents('/events/' + eventId);
  expect(host.textContent).toContain('no longer available');
  expect(send.mock.calls.some(([url]) => url === '/api/events/favorites')).toBe(
    false,
  );
});

test.each([403, 404, 503])(
  'admin read %i offers the right recovery and stays in management',
  async (status) => {
    const path =
      status === 404 ? '/admin/events/' + eventId + '/edit' : '/admin/events';
    send.mockResolvedValueOnce(new Response(null, { status }));
    await openEvents(path, true);
    const main = host.querySelector('main')!;

    if (status === 403)
      expect(main.textContent).toContain('administrator account');
    if (status === 404)
      expect(main.querySelector('a')?.getAttribute('href')).toBe(
        '/admin/events',
      );
    if (status === 503) {
      await press('Retry');
      expect(host.querySelector('main h1')?.textContent).toBe(
        'Manage regional events',
      );
      expect(main.textContent).toContain('Festival');
    }
  },
);

test('admin navigation puts focus on the contextual heading without losing it on load', async () => {
  await openEvents('/account', true);
  const activeHeading = (title: string) => {
    const headings = [...host.querySelectorAll('main h1')];
    expect(headings.map((heading) => heading.textContent)).toEqual([title]);
    expect(document.activeElement).toBe(headings[0]);
    return headings[0];
  };

  await follow('Manage regional events');
  activeHeading('Manage regional events');
  await follow('Create event');
  activeHeading('Create regional event');
  await follow('Manage regional events');
  activeHeading('Manage regional events');

  const detail = pendingResponse();
  send.mockReturnValueOnce(detail.promise);
  await follow('Edit');
  const heading = activeHeading('Edit regional event');
  expect(host.querySelector('main form')).toBeNull();
  await act(async () => detail.resolve(Response.json(festival)));
  expect(activeHeading('Edit regional event')).toBe(heading);
  expect(host.querySelector('main form')).not.toBeNull();
});

test.each([
  ['/admin/events', 'Manage regional events'],
  ['/admin/events/' + eventId + '/edit', 'Edit regional event'],
])(
  'keyboard retry keeps focus through another 503 and recovery on %s',
  async (path, title) => {
    send.mockResolvedValueOnce(new Response(null, { status: 503 }));
    await openEvents(path, true);
    const main = host.querySelector('main')!;
    let finish!: (response: Response) => void;
    send.mockReturnValueOnce(
      new Promise<Response>((resolve) => {
        finish = resolve;
      }),
    );

    async function activateRetry() {
      const button = main.querySelector('button')!;
      expect(button.textContent).toBe('Retry');
      button.focus();
      expect(document.activeElement).toBe(button);
      // jsdom does not synthesize the native click from Enter.
      await act(async () => button.click());
    }

    await activateRetry();
    expect(main.textContent).toContain('Loading events');
    const target = document.activeElement!;
    expect(main.contains(target)).toBe(true);
    expect(target.getAttribute('aria-labelledby')).toBe(
      main.querySelector('h1')?.id,
    );
    await act(async () => finish(new Response(null, { status: 503 })));
    expect(main.textContent).toContain('Could not load');
    expect(document.activeElement).toBe(target);
    await activateRetry();
    expect(main.querySelector('h1')?.textContent).toBe(title);
    expect(main.querySelector('form, ul')).not.toBeNull();
    expect(document.activeElement).toBe(target);
  },
);

async function draftEvent() {
  await openEvents('/admin/events/new', true);
  const form = host.querySelector<HTMLFormElement>('main form')!;
  for (const key of [
    'name',
    'description',
    'cityCode',
    'startDate',
    'endDate',
  ] as const)
    (form.elements.namedItem(key) as HTMLInputElement).value = festival[key];
  act(() =>
    form
      .querySelector('select')!
      .dispatchEvent(new Event('change', { bubbles: true })),
  );
  return form;
}
test.each(['lost', 'bad-body', '503'])(
  'uncertain create (%s) retains draft and cannot send another POST',
  async (outcome) => {
    const form = await draftEvent();
    if (outcome === 'lost')
      send.mockRejectedValueOnce(new TypeError('connection lost'));
    else
      send.mockResolvedValueOnce(
        outcome === '503'
          ? new Response(null, { status: 503 })
          : Response.json({}, { status: 201 }),
      );
    await act(async () => form.requestSubmit());
    expect(form.querySelector<HTMLInputElement>('[name=name]')?.value).toBe(
      'Festival',
    );
    expect(
      form.querySelector<HTMLButtonElement>('[type=submit]')?.disabled,
    ).toBe(true);
    await act(async () => form.requestSubmit());
    const link = form.querySelector<HTMLAnchorElement>(
      'a[href="/admin/events"]',
    )!;
    expect(link.textContent).toBe('Check event list');
    await act(async () => link.click());
    expect(location.pathname).toBe('/admin/events');
    expect(
      send.mock.calls.filter(([, init]) => init?.method === 'POST'),
    ).toHaveLength(1);
  },
);
test('a definitive validation rejection allows a corrected creation', async () => {
  const form = await draftEvent();
  send.mockResolvedValueOnce(new Response(null, { status: 422 }));
  await act(async () => form.requestSubmit());
  expect(form.querySelector<HTMLButtonElement>('[type=submit]')?.disabled).toBe(
    false,
  );
  (form.elements.namedItem('name') as HTMLInputElement).value = 'Updated';
  await act(async () => form.requestSubmit());
  expect(location.pathname).toBe('/admin/events');
});

const expired = {
  ...member,
  status: 'EXPIRED',
  validUntil: '2020-02-01T00:00:00Z',
};
test.each([
  ['a Standard member', () => Response.json(standard), 'Standard'],
  ['an active Premium member', () => Response.json(member), 'Premium'],
  ['an expired Premium member', () => Response.json(expired), 'Standard'],
  [
    'a failed membership check',
    () => new Response(null, { status: 503 }),
    'Not available right now',
  ],
  [
    'a membership check without an answer',
    () => new Promise<Response>(() => {}),
    'Checking…',
  ],
])(
  'CP-PROFILE-S01, U01: %s can read and edit the profile',
  async (_name, membership, label) => {
    let stored = {
      customerId: 'a',
      email: 'synthetic@example.test',
      phone: { dialCode: '+1', number: '4165550123' },
      countryOfResidence: 'CA',
      birthday: '1999-04-02',
      passportNumber: null,
      authMethod: 'LOCAL',
    };
    send.mockImplementation(async (input, init) => {
      if (String(input) === '/api/memberships/me') return membership();
      if (init?.method === 'PATCH')
        stored = { ...stored, ...JSON.parse(init.body as string) };
      return Response.json(stored);
    });
    history.replaceState(null, '', '/account/profile');
    portalSession.signIn(customer('a'));
    await act(async () => root.render(<PortalRoot />));
    const passport = () =>
      host
        .querySelector('form')!
        .elements.namedItem('passportNumber') as HTMLInputElement;
    expect(host.querySelector('.profile__account')?.textContent).toContain(
      'Membership' + label,
    );
    passport().value = 'B1234567';
    await act(async () => host.querySelector('form')!.requestSubmit());
    expect(host.textContent).toContain('Your changes are saved.');
    expect(stored.passportNumber).toBe('B1234567');
    expect(passport().value).toBe('B1234567');
  },
);

/** Identity with two customers: the bearer token decides whose profile it reads or changes. */
function twoCustomers() {
  const person = (customerId: string, number: string) => ({
    customerId,
    email: customerId + '@example.test',
    phone: { dialCode: '+1', number },
    countryOfResidence: 'CA',
    birthday: '1999-04-02',
    passportNumber: null as string | null,
    authMethod: 'LOCAL',
  });
  const stored: Record<string, ReturnType<typeof person>> = {
    a: person('a', '4165550123'),
    b: person('b', '4165550199'),
  };
  const expiredTokens = new Set<string>();
  const patches: string[] = [];
  let hold: Promise<void> | undefined;
  send.mockImplementation(async (input, init) => {
    const path = String(input);
    if (path === '/api/memberships/me') return Response.json(standard);
    // The tabs share one refresh cookie, and another tab has signed in as b.
    if (path === '/api/auth/tokens/refresh')
      return Response.json({
        accessToken: 'synthetic-b',
        tokenType: 'Bearer',
        expiresInSeconds: 900,
        customer: { customerId: 'b', role: 'CUSTOMER', email: null },
      });
    const token = new Headers(init?.headers)
      .get('Authorization')!
      .replace('Bearer synthetic-', '');
    if (init?.method === 'PATCH') patches.push(token);
    if (expiredTokens.has(token)) return new Response(null, { status: 401 });
    if (init?.method === 'PATCH') {
      stored[token] = {
        ...stored[token]!,
        ...JSON.parse(init.body as string),
      };
      await hold;
    }
    return Response.json(stored[token]);
  });
  return {
    stored,
    patches,
    expire: (id: string) => expiredTokens.add(id),
    holdSaves() {
      let release!: () => void;
      hold = new Promise((resolve) => (release = resolve));
      return release;
    },
  };
}
async function editPassportAsA() {
  history.replaceState(null, '', '/account/profile');
  portalSession.signIn(customer('a'));
  await act(async () => root.render(<PortalRoot />));
  expect(host.textContent).toContain('a@example.test');
  profileField('passportNumber').value = 'A-ONLY-1';
}
const profileField = (name: string) =>
  host
    .querySelector('.profile form')!
    .querySelector<HTMLInputElement>(`[name="${name}"]`)!;
function expectUntouchedB() {
  expect(host.textContent).toContain('b@example.test');
  expect(host.textContent).not.toContain('a@example.test');
  expect(host.textContent).not.toContain('Your changes are saved');
  expect(profileField('phone.number').value).toBe('4165550199');
  expect(profileField('passportNumber').value).toBe('');
}

test('CP-PROFILE-U01: an edit is never repeated for the customer who signed in from another tab', async () => {
  const identity = twoCustomers();
  await editPassportAsA();
  identity.expire('a');
  await act(async () => host.querySelector('form')!.requestSubmit());
  expect(identity.patches).toEqual(['a']);
  expect(identity.stored.a!.passportNumber).toBeNull();
  expect(identity.stored.b!.passportNumber).toBeNull();
  expectUntouchedB();
});

test('CP-PROFILE-S01: a late answer to the former customer changes nothing on the next profile', async () => {
  const identity = twoCustomers();
  await editPassportAsA();
  const release = identity.holdSaves();
  await act(async () => host.querySelector('form')!.requestSubmit());
  await act(async () => portalSession.signIn(customer('b')));
  expectUntouchedB();
  await act(async () => release());
  expect(identity.patches).toEqual(['a']);
  expect(identity.stored.a!.passportNumber).toBe('A-ONLY-1');
  expect(identity.stored.b!.passportNumber).toBeNull();
  expectUntouchedB();
});

const premiumPayment = 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1002';

test.each(['retry', 'disabled'] as const)(
  'existing sandbox payment is checked safely when configuration is %s',
  async (mode) => {
    vi.stubEnv('VITE_STRIPE_SANDBOX_CHECKOUT', 'true');
    let configReads = 0;
    send.mockImplementation(async (input) => {
      const path = String(input);
      if (path === '/api/memberships/me') return Response.json(standard);
      if (path === '/api/payments/config') {
        configReads++;
        if (mode === 'disabled') return Response.json({ publishableKey: null });
        return configReads === 1
          ? new Response(null, { status: 503 })
          : Response.json({ publishableKey: 'pk_test_fixture' });
      }
      if (path === '/api/payments/' + premiumPayment)
        return Response.json({
          paymentId: premiumPayment,
          purpose: 'PREMIUM',
          status: 'REQUIRES_ACTION',
          amountUsd: 100,
          currency: 'USD',
          amountMinor: 10000,
          cardAttemptPending: true,
        });
      return new Response(null, { status: 503 });
    });
    portalSession.signIn({
      accessToken: '<SYNTHETIC_JWE>',
      expiresInSeconds: 900,
      customerId: 'c-1',
      role: 'CUSTOMER',
    });
    history.replaceState(
      null,
      '',
      '/account/premium?paymentId=' + premiumPayment,
    );
    await act(async () => root.render(<PortalRoot />));
    if (mode === 'retry') {
      const retry = [...host.querySelectorAll('button')].find((button) =>
        button.textContent?.includes('Retry payment options'),
      );
      expect(retry).toBeTruthy();
      await act(async () => retry!.click());
      expect(configReads).toBe(2);
    }
    expect(
      send.mock.calls.some(
        ([input, init]) =>
          String(input) === '/api/payments/' + premiumPayment &&
          init?.method === 'GET',
      ),
    ).toBe(true);
    expect(
      send.mock.calls.some(
        ([input, init]) =>
          String(input) === '/api/memberships/premium/checkout' &&
          init?.method === 'POST',
      ),
    ).toBe(false);
    expect(
      [...host.querySelectorAll('button')].some(
        (button) => button.textContent === 'Buy Premium' && !button.disabled,
      ),
    ).toBe(false);
  },
);

test.each(['unchanged', 'changed'] as const)(
  'disabled checkout can check only a matching saved payment ID (%s)',
  async (mode) => {
    vi.stubEnv('VITE_STRIPE_SANDBOX_CHECKOUT', 'true');
    const attempt = 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1005';
    const storage = 'roomscanner:sandbox:premium:c-1';
    localStorage.setItem(storage, attempt);
    localStorage.setItem(storage + ':payment', premiumPayment);
    try {
      send.mockImplementation(async (input) => {
        const path = String(input);
        if (path === '/api/memberships/me') return Response.json(standard);
        if (path === '/api/payments/config')
          return Response.json({ publishableKey: null });
        if (path === '/api/payments/' + premiumPayment)
          return Response.json({
            paymentId: premiumPayment,
            purpose: 'PREMIUM',
            status: 'REQUIRES_ACTION',
            amountUsd: 100,
            currency: 'USD',
            amountMinor: 10000,
            cardAttemptPending: true,
          });
        if (path === '/api/payments/' + premiumPayment + '/verify')
          return Response.json({ status: 'REQUIRES_ACTION' });
        return new Response(null, { status: 503 });
      });
      portalSession.signIn({
        accessToken: '<SYNTHETIC_JWE>',
        expiresInSeconds: 900,
        customerId: 'c-1',
        role: 'CUSTOMER',
      });
      history.replaceState(null, '', '/account/premium');
      await act(async () => root.render(<PortalRoot />));
      expect(host.textContent).toContain('Standard membership');
      const check = [...host.querySelectorAll('button')].find(
        (button) => button.textContent === 'Check original payment',
      );
      expect(check).toBeTruthy();
      if (mode === 'changed') {
        const newer = 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1006';
        localStorage.setItem(storage + ':payment', newer);
        await act(async () => check!.click());
        expect(location.search).toBe('');
        expect(localStorage.getItem(storage + ':payment')).toBe(newer);
        expect(
          send.mock.calls.some(
            ([input]) =>
              String(input).startsWith('/api/payments/') &&
              String(input) !== '/api/payments/config',
          ),
        ).toBe(false);
        expect(
          send.mock.calls.some(
            ([input, init]) =>
              String(input) === '/api/memberships/premium/checkout' &&
              init?.method === 'POST',
          ),
        ).toBe(false);
        expect(host.textContent).not.toContain('Check original payment');
        return;
      }
      await act(async () => check!.click());
      expect(location.search).toBe('?paymentId=' + premiumPayment);
      expect(
        send.mock.calls.some(
          ([input, init]) =>
            String(input) === '/api/payments/' + premiumPayment &&
            init?.method === 'GET',
        ),
      ).toBe(true);
      const verify = [...host.querySelectorAll('button')].find(
        (button) => button.textContent === 'Check membership status',
      );
      await act(async () => verify!.click());
      expect(
        send.mock.calls.some(
          ([input, init]) =>
            String(input) === '/api/payments/' + premiumPayment + '/verify' &&
            init?.method === 'POST',
        ),
      ).toBe(true);
      expect(
        send.mock.calls.some(
          ([input, init]) =>
            (String(input) === '/api/memberships/premium/checkout' ||
              String(input).endsWith('/card')) &&
            init?.method === 'POST',
        ),
      ).toBe(false);
      expect(localStorage.getItem(storage)).toBe(attempt);
    } finally {
      localStorage.removeItem(storage);
      localStorage.removeItem(storage + ':payment');
    }
  },
);

test.each(['disabled', 'retry'] as const)(
  'a saved checkout key waits for available configuration and an explicit same-key retry (%s)',
  async (mode) => {
    vi.stubEnv('VITE_STRIPE_SANDBOX_CHECKOUT', 'true');
    const attempt = 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1005';
    const storage = 'roomscanner:sandbox:premium:c-1';
    localStorage.setItem(storage, attempt);
    localStorage.removeItem(storage + ':payment');
    let configReads = 0;
    try {
      send.mockImplementation(async (input, init) => {
        const path = String(input);
        if (path === '/api/memberships/me') return Response.json(standard);
        if (path === '/api/payments/config') {
          configReads++;
          if (mode === 'disabled')
            return Response.json({ publishableKey: null });
          return configReads === 1
            ? new Response(null, { status: 503 })
            : Response.json({ publishableKey: 'pk_test_fixture' });
        }
        if (path === '/api/memberships/premium/checkout') {
          expect(init?.method).toBe('POST');
          expect(new Headers(init?.headers).get('Idempotency-Key')).toBe(
            attempt,
          );
          expect(JSON.parse(String(init?.body))).toEqual({
            returnPath: '/account/premium',
          });
          return Response.json({
            paymentId: premiumPayment,
            status: 'REQUIRES_ACTION',
            amountUsd: 100,
            checkoutUrl: '/account/premium?paymentId=' + premiumPayment,
          });
        }
        if (path === '/api/payments/' + premiumPayment)
          return Response.json({
            paymentId: premiumPayment,
            purpose: 'PREMIUM',
            status: 'REQUIRES_ACTION',
            amountUsd: 100,
            currency: 'USD',
            amountMinor: 10000,
            cardAttemptPending: true,
          });
        return new Response(null, { status: 503 });
      });
      portalSession.signIn({
        accessToken: '<SYNTHETIC_JWE>',
        expiresInSeconds: 900,
        customerId: 'c-1',
        role: 'CUSTOMER',
      });
      history.replaceState(null, '', '/account/premium');
      const button = (text: string) =>
        [...host.querySelectorAll('button')].find(
          (element) => element.textContent === text,
        );
      const checkoutCalls = () =>
        send.mock.calls.filter(
          ([input]) => String(input) === '/api/memberships/premium/checkout',
        );
      await act(async () => root.render(<PortalRoot />));
      expect(host.textContent).toContain('Standard membership');
      expect(button('Recover original checkout')).toBeUndefined();
      expect(button('Check original payment')).toBeUndefined();
      expect(checkoutCalls()).toHaveLength(0);
      expect(localStorage.getItem(storage)).toBe(attempt);
      if (mode === 'retry') {
        const retry = button('Retry payment options');
        expect(retry).toBeTruthy();
        await act(async () => retry!.click());
        expect(configReads).toBe(2);
        expect(checkoutCalls()).toHaveLength(0);
        const recover = button('Recover original checkout');
        expect(recover).toBeTruthy();
        await act(async () => recover!.click());
        expect(checkoutCalls()).toHaveLength(1);
        expect(location.search).toBe('?paymentId=' + premiumPayment);
        expect(localStorage.getItem(storage + ':payment')).toBe(premiumPayment);
      } else {
        expect(button('Retry payment options')).toBeUndefined();
        expect(localStorage.getItem(storage + ':payment')).toBeNull();
      }
      expect(localStorage.getItem(storage)).toBe(attempt);
      expect(
        send.mock.calls.some(
          ([input, init]) =>
            String(input).endsWith('/card') && init?.method === 'POST',
        ),
      ).toBe(false);
    } finally {
      localStorage.removeItem(storage);
      localStorage.removeItem(storage + ':payment');
    }
  },
);

test('a stale card configuration cannot start a new checkout', async () => {
  vi.stubEnv('VITE_STRIPE_SANDBOX_CHECKOUT', 'true');
  let reads = 0;
  send.mockImplementation(async (input) => {
    const path = String(input);
    if (path === '/api/memberships/me') return Response.json(standard);
    if (path === '/api/payments/config')
      return Response.json({
        publishableKey: ++reads === 1 ? 'pk_test_fixture' : null,
      });
    return new Response(null, { status: 503 });
  });
  portalSession.signIn({
    accessToken: '<SYNTHETIC_JWE>',
    expiresInSeconds: 900,
    customerId: 'c-1',
    role: 'CUSTOMER',
  });
  history.replaceState(null, '', '/account/premium');
  await act(async () => root.render(<PortalRoot />));
  const buy = [...host.querySelectorAll('button')].find(
    (button) => button.textContent === 'Buy Premium',
  );
  expect(buy).toBeTruthy();
  await act(async () => buy!.click());
  expect(reads).toBeGreaterThan(1);
  expect(
    send.mock.calls.some(
      ([input, init]) =>
        String(input) === '/api/memberships/premium/checkout' &&
        init?.method === 'POST',
    ),
  ).toBe(false);
});
