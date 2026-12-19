// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { portalSession } from '../features/sign-in/session';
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
  expect(host.textContent).not.toContain('requires active Premium');
});

test.each([
  null,
  { ...member, validUntil: '2099-01-01' },
  { ...member, startedAt: null },
])('invalid membership fails closed (%j)', async (payload) => {
  send.mockResolvedValueOnce(Response.json(payload));
  await openMembership();
  expect(host.textContent).toContain('couldn’t load your membership');
});
