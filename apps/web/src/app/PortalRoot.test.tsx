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
  const order = '/trips/ab004e2e-8a21-7bd0-8c15-1e33cb4d1002?source=inbox';
  await signInFrom('/sign-in?' + new URLSearchParams({ returnTo: order }));
  expect(location.pathname + location.search).toBe(order);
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
