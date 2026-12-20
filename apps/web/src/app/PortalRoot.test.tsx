// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { portalSession, sessionHint } from '../features/sign-in/session';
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
  history.replaceState(null, '', '/');
  send.mockReset();
  vi.unstubAllGlobals();
});

async function signInFrom(href: string) {
  history.replaceState(null, '', href);
  await act(async () => root.render(<PortalRoot />));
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
  sessionHint.remember();
  history.replaceState(null, '', target);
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
  sessionHint.remember();
  history.replaceState(null, '', '/account');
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
  await act(async () => answer(new Response(null, { status: 503 })));
  const retry = host.querySelector<HTMLButtonElement>('main button')!;
  expect(retry.textContent).toBe('Retry session check');

  send.mockImplementationOnce(async () => session());
  await act(async () => retry.click());
  expect(host.querySelector('main')?.textContent).toContain('My reviews');
  expect(location.pathname).toBe('/account');
});

test('CP-LOGIN-M03: sign-out reports a failure, then returns Home as a guest', async () => {
  await signInFrom('/sign-in');
  const button = () =>
    [...host.querySelectorAll<HTMLButtonElement>('main button')].find((item) =>
      /Sign(ing)? out/.test(item.textContent ?? ''),
    )!;
  button().focus();
  await act(async () => button().click());
  expect(host.querySelector('[role="alert"]')?.textContent).toContain(
    'you are still signed in',
  );
  expect(document.activeElement).toBe(button());

  let answer!: (response: Response) => void;
  send.mockClear();
  send.mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        answer = resolve;
      }),
  );
  await act(async () => button().click());
  expect(button().getAttribute('aria-disabled')).toBe('true');
  await act(async () => button().click());
  expect(send).toHaveBeenCalledTimes(1);
  await act(async () => answer(new Response(null, { status: 204 })));

  expect(location.pathname).toBe('/');
  expect(portalSession.getSession()).toEqual({ status: 'signed-out' });
  expect(document.activeElement).toBe(
    document.getElementById('portal-content'),
  );
  await act(async () =>
    host.querySelector<HTMLAnchorElement>('nav a[href="/account"]')!.click(),
  );
  expect(host.querySelector('main')?.textContent).toContain(
    'Sign in to continue',
  );
});
