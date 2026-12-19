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

const session = () =>
  Response.json({
    accessToken: '<SYNTHETIC_JWE>',
    tokenType: 'Bearer',
    expiresInSeconds: 900,
    customer: { customerId: 'c-1', role: 'CUSTOMER', email: null },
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
