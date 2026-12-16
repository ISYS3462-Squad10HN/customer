// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { CustomerPortal } from './CustomerPortal';
import { navigate } from './navigation';
import { fixtureService } from '../../examples/trips/fixtures';

const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
const login = {
  status: 'signed-in' as const,
  admin: false,
  premium: true,
  sessionKey: 'first',
  bookings: fixtureService('normal'),
};
const suggestions = [
  {
    type: 'EVENT_ROOMS_SUGGESTED',
    notificationId: 'seoul',
    event: {
      name: 'Seoul festival',
      city: 'Seoul',
      country: 'KR',
      cityCode: 'KR-SEL',
    },
  },
];
beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  document.body.append(host);
  root = createRoot(host);
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  history.replaceState(null, '', '/');
  vi.unstubAllGlobals();
});

test('protected links preserve the destination and signed-out visitors can return to Search', async () => {
  history.replaceState(null, '', '/trips/123?source=inbox');
  await act(async () => root.render(<CustomerPortal />));
  expect(host.querySelector('main a')?.getAttribute('href')).toBe(
    '/sign-in?returnTo=%2Ftrips%2F123%3Fsource%3Dinbox',
  );
  expect(host.querySelector('main a[href="/search"]')).toBeTruthy();
  await act(async () => navigate('/sign-in'));
  // The sign-in page replaces the placeholder; Search stays in the shared header.
  expect(host.querySelector('main h1')?.textContent).toBe('Sign in');
  expect(host.querySelector('main a[href="/register"]')).toBeTruthy();
  expect(
    host.querySelector('nav[aria-label="Primary"] a[href="/search"]'),
  ).toBeTruthy();
});

test('Trips opens the selected order and drops it when the login changes', async () => {
  history.replaceState(null, '', '/trips');
  await act(async () => root.render(<CustomerPortal session={login} />));
  const button = host.querySelector<HTMLButtonElement>('[data-trip-open]')!;
  await act(async () => button.click());
  expect(location.pathname).toBe('/trips/' + button.dataset.tripOpen);
  expect(host.textContent).toContain('Back to Trips');
  expect(host.textContent).toContain('Asakusa Sakura Homestay');
  await act(async () =>
    root.render(
      <CustomerPortal
        session={{
          ...login,
          sessionKey: 'next',
          bookings: fixtureService('unauthorized'),
        }}
      />,
    ),
  );
  expect(host.textContent).not.toContain('Asakusa Sakura Homestay');
  await act(async () => root.render(<CustomerPortal />));
  expect(host.textContent).not.toContain('Back to Trips');
});

test('Inbox distinguishes unavailable and empty snapshots, hides restricted data and keeps the search market', async () => {
  history.replaceState(null, '', '/inbox');
  await act(async () => root.render(<CustomerPortal session={login} />));
  expect(host.textContent).toContain('currently unavailable');
  await act(async () =>
    root.render(<CustomerPortal session={{ ...login, suggestions: [] }} />),
  );
  expect(host.textContent).toContain('No event suggestions yet');
  await act(async () =>
    root.render(<CustomerPortal session={{ ...login, suggestions }} />),
  );
  expect(host.textContent).toContain('Seoul festival');
  await act(async () =>
    root.render(
      <CustomerPortal session={{ ...login, suggestions, premium: false }} />,
    ),
  );
  expect(host.textContent).not.toContain('Seoul festival');
  await act(async () =>
    host.querySelector<HTMLAnchorElement>('main a')!.click(),
  );
  expect(location.pathname).toBe('/account/premium');
  await act(async () => navigate('/inbox'));
  await act(async () =>
    root.render(<CustomerPortal session={{ ...login, suggestions }} />),
  );
  vi.stubGlobal(
    'fetch',
    vi.fn(async () =>
      Response.json({ items: [], nextCursor: null, hasMore: false }),
    ),
  );
  vi.stubGlobal('matchMedia', () => ({
    matches: false,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
  await act(async () =>
    host.querySelector<HTMLAnchorElement>('main a')!.click(),
  );
  expect(location.pathname + location.search).toBe(
    '/search?city=Seoul&country=KR&cityCode=KR-SEL',
  );
  expect(document.activeElement).toBe(host.querySelector('main'));
});
