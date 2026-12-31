// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import type { InboxNotification } from '../features/event-suggestions/EventSuggestionInbox';
import { CustomerPortal, availablePages } from './CustomerPortal';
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
  vi.useRealTimers();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});

test('Inbox pushes a cancellation once even without Premium and keeps event details private', async () => {
  history.replaceState(null, '', '/inbox');
  let refresh!: () => void;
  const cancel = {
    type: 'BOOKING_CANCELLED',
    notificationId: 'cancel',
    read: false,
    createdAt: '2026-12-01T10:00:00Z',
  };
  const inboxSource = {
    load: vi
      .fn()
      .mockResolvedValueOnce(suggestions)
      .mockResolvedValue([
        ...suggestions,
        cancel,
        cancel,
        { type: 'MEMBERSHIP_EXPIRED', notificationId: 'expiry' },
      ]),
    subscribe: (notify: () => void) => {
      refresh = notify;
      return () => {};
    },
  };
  await act(async () =>
    root.render(
      <CustomerPortal session={{ ...login, premium: false, inboxSource }} />,
    ),
  );
  expect(host.textContent).toContain('No updates yet');
  await act(async () => refresh());
  expect(host.textContent).not.toContain('Seoul festival');
  expect(host.querySelectorAll('article')).toHaveLength(2);
  expect(host.querySelector('article a')?.getAttribute('href')).toBe('/trips');
  expect(host.textContent).toContain('Booking cancelled');
  expect(host.textContent).toContain('Premium membership expired');
});

test('password reset pages stay unavailable unless the build enables them', async () => {
  expect(availablePages(false)).not.toHaveProperty('forgotPassword');
  expect(availablePages(false)).not.toHaveProperty('resetPassword');
  expect(availablePages(true)).toHaveProperty('forgotPassword');
  expect(availablePages(true)).toHaveProperty('resetPassword');
  // A reset link from an email lands on the unavailable page and sends nothing.
  const fetch = vi.fn();
  vi.stubGlobal('fetch', fetch);
  history.replaceState(null, '', '/reset-password#token=synthetic');
  await act(async () => root.render(<CustomerPortal />));
  expect(host.querySelector('main')?.textContent).toContain(
    'This page is currently unavailable.',
  );
  await act(async () => navigate('/forgot-password'));
  expect(host.querySelector('main form')).toBeNull();
  expect(fetch).not.toHaveBeenCalled();
});

test.each([
  '?code=synthetic&state=synthetic',
  '?error=access_denied&state=synthetic',
  '?error=server_error',
  '',
])(
  'a build without Google opens the sign-in form for its reply %s and sends nothing',
  async (query) => {
    vi.stubEnv('VITE_SSO_GOOGLE', '');
    const fetch = vi.fn();
    vi.stubGlobal('fetch', fetch);
    history.replaceState(null, '', '/sign-in/complete' + query);
    await act(async () => root.render(<CustomerPortal />));
    expect(location.pathname + location.search).toBe('/sign-in');
    expect(host.querySelector('main h1')?.textContent).toBe('Sign in');
    expect(host.querySelector('main input[name="password"]')).toBeTruthy();
    expect(host.innerHTML).not.toMatch(/google|sso/i);
    expect(fetch).not.toHaveBeenCalled();
  },
);

test('a protected link opens the sign-in form, says why and keeps the destination', async () => {
  history.replaceState(null, '', '/trips/123?source=inbox');
  await act(async () => root.render(<CustomerPortal />));
  expect(location.pathname + location.search).toBe(
    '/sign-in?returnTo=%2Ftrips%2F123%3Fsource%3Dinbox',
  );
  expect(host.querySelector('main h1')?.textContent).toBe('Sign in');
  const lead = () => host.querySelector('.auth__lead')?.textContent;
  expect(lead()).toContain('To open Order details, sign in first.');
  expect(host.querySelector('main a[href="/search"]')).toBeTruthy();
  // Opened directly, or for a page that needs no account, the form gives no reason.
  for (const href of ['/sign-in', '/sign-in?returnTo=%2Fsearch']) {
    await act(async () => navigate(href));
    expect(lead()).toBe(
      'Use the email or phone number of your RoomScanner account.',
    );
  }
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

test('the entitlement ends at the Commerce instant across Inbox and protected event routes', async () => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2027-01-01T14:59:59.999Z'));
  history.replaceState(null, '', '/inbox');
  await act(async () =>
    root.render(
      <CustomerPortal
        session={{
          ...login,
          suggestions,
          premiumUntil: '2027-01-02T00:00:00+09:00',
        }}
      />,
    ),
  );
  expect(host.textContent).toContain('Seoul festival');
  act(() => vi.advanceTimersByTime(1));
  expect(host.textContent).toContain('Standard membership');
  expect(host.textContent).not.toContain('Seoul festival');
  for (const path of ['/events/favourites', '/events/festival']) {
    await act(async () => navigate(path));
    expect(host.textContent).toContain('requires active Premium');
  }
  await act(async () => navigate('/admin/events/new'));
  expect(host.textContent).toContain('Access denied');
});

test('a changed expiry is checked before the same session can load private history', async () => {
  vi.useFakeTimers();
  history.replaceState(null, '', '/inbox');
  const now = Date.now();
  const session = {
    ...login,
    premiumUntil: new Date(now + 60_000).toISOString(),
  };
  await act(async () => root.render(<CustomerPortal session={session} />));
  vi.setSystemTime(now + 2_000);
  const source = {
    load: vi.fn().mockResolvedValue([]),
    subscribe: vi.fn(() => () => {}),
  };
  await act(async () =>
    root.render(
      <CustomerPortal
        session={{
          ...session,
          premiumUntil: new Date(now + 1_000).toISOString(),
          suggestionSource: source,
        }}
      />,
    ),
  );
  expect(source.load).not.toHaveBeenCalled();
  expect(host.textContent).toContain('Standard membership');
});

test('an already expired login cannot start loading history after an idle guest session', async () => {
  vi.useFakeTimers();
  history.replaceState(null, '', '/inbox');
  await act(async () => root.render(<CustomerPortal />));
  const premiumUntil = new Date(Date.now() + 1000).toISOString();
  vi.setSystemTime(Date.now() + 2000);
  const source = {
    load: vi.fn().mockResolvedValue([]),
    subscribe: vi.fn(() => () => {}),
  };
  await act(async () =>
    root.render(
      <CustomerPortal
        session={{ ...login, premiumUntil, suggestionSource: source }}
      />,
    ),
  );
  expect(source.load).not.toHaveBeenCalled();
  expect(host.textContent).toContain('Standard membership');
});

test('invalid entitlement never opens protected suggestions, including after a sleeping tab resumes', async () => {
  vi.useFakeTimers();
  history.replaceState(null, '', '/inbox');
  for (const premiumUntil of [
    null,
    'bad-date',
    new Date(Date.now() + 1000).toISOString(),
  ]) {
    await act(async () =>
      root.render(
        <CustomerPortal session={{ ...login, suggestions, premiumUntil }} />,
      ),
    );
    if (premiumUntil?.endsWith('Z')) {
      expect(host.textContent).toContain('Seoul festival');
      vi.setSystemTime(Date.now() + 2000);
      act(() => window.dispatchEvent(new Event('focus')));
    }
    expect(host.textContent).not.toContain('Seoul festival');
  }
});

test('Inbox refresh preserves View Trips focus while clearing restricted suggestions', async () => {
  history.replaceState(null, '', '/inbox');
  const pending: Array<(items: InboxNotification[]) => void> = [];
  let invalidate!: () => void;
  const inboxSource = {
    load: () =>
      new Promise<InboxNotification[]>((resolve) => pending.push(resolve)),
    subscribe: (notify: () => void) => {
      invalidate = notify;
      return () => {};
    },
  };
  await act(async () =>
    root.render(<CustomerPortal session={{ ...login, inboxSource }} />),
  );
  const booking = { type: 'BOOKING_CANCELLED', notificationId: 'cancel' };
  await act(async () => pending[0]!([booking, ...suggestions]));
  const link = host.querySelector<HTMLAnchorElement>(
    'article a[href="/trips"]',
  )!;
  expect(host.textContent).toContain('Seoul festival');
  link.focus();
  act(() => invalidate());
  expect(document.activeElement).toBe(link);
  expect(host.textContent).not.toContain('Seoul festival');
  act(() => invalidate());
  await act(async () => pending[1]!(suggestions));
  expect(host.textContent).not.toContain('Seoul festival');
  expect(document.activeElement).toBe(link);
  await act(async () =>
    pending[2]!([
      { type: 'REFUND_COMPLETED', notificationId: 'refund' },
      booking,
    ]),
  );
  expect(host.textContent).toContain('Refund completed');
  expect(document.activeElement).toBe(link);
  act(() => invalidate());
  act(() =>
    root.render(
      <CustomerPortal
        session={{ ...login, sessionKey: 'second', inboxSource }}
      />,
    ),
  );
  expect(host.textContent).not.toContain('Booking cancelled');
});

test('failed Inbox refresh retains the focused booking through retry and hides suggestions', async () => {
  history.replaceState(null, '', '/inbox');
  let invalidate!: () => void;
  const booking = { type: 'BOOKING_CANCELLED', notificationId: 'cancel' };
  let recover!: (items: InboxNotification[]) => void;
  const inboxSource = {
    load: vi
      .fn()
      .mockResolvedValueOnce([booking, ...suggestions])
      .mockRejectedValueOnce(new Error('503'))
      .mockImplementationOnce(
        () =>
          new Promise<InboxNotification[]>((resolve) => {
            recover = resolve;
          }),
      ),
    subscribe: (notify: () => void) => {
      invalidate = notify;
      return () => {};
    },
  };
  await act(async () =>
    root.render(<CustomerPortal session={{ ...login, inboxSource }} />),
  );
  const link = host.querySelector<HTMLAnchorElement>(
    'article a[href="/trips"]',
  )!;
  link.focus();
  await act(async () => invalidate());
  expect(document.activeElement).toBe(link);
  expect(host.textContent).not.toContain('Seoul festival');
  expect(host.textContent).toContain('Could not refresh');
  const retry = host.querySelector<HTMLButtonElement>(
    '[aria-label="Inbox history"] button',
  )!;
  retry.focus();
  act(() => retry.click());
  expect(document.activeElement).toBe(
    host.querySelector('[aria-label="Inbox history"]'),
  );
  expect(link.isConnected).toBe(true);
  expect(host.textContent).not.toContain('Seoul festival');
  link.focus();
  await act(async () => recover([booking, ...suggestions]));
  expect(document.activeElement).toBe(link);
  expect(host.textContent).toContain('Seoul festival');
  expect(host.textContent).not.toContain('Could not refresh');
});

test('reconnect replaces history, drops late replies and isolates the next signed-in customer', async () => {
  history.replaceState(null, '', '/inbox');
  const pending: Array<(items: InboxNotification[]) => void> = [];
  const stop = vi.fn();
  let invalidate!: () => void;
  const source = {
    load: vi.fn(
      (_signal: AbortSignal) =>
        new Promise<InboxNotification[]>((resolve) => pending.push(resolve)),
    ),
    subscribe: (refresh: () => void) => {
      invalidate = refresh;
      return stop;
    },
  };
  const first = { ...login, suggestionSource: source };
  await act(async () => root.render(<CustomerPortal session={first} />));
  expect(host.querySelector('[role=status]')?.textContent).toContain(
    'Checking event',
  );
  const unread = { ...suggestions[0]!, read: false };
  await act(async () => pending[0]!([unread, unread]));
  expect(host.querySelectorAll('article')).toHaveLength(1);
  expect(host.textContent).toContain('Unread');
  const link = host.querySelector<HTMLAnchorElement>('article a')!;
  expect(link.getAttribute('href')).toBe(
    '/search?city=Seoul&country=KR&cityCode=KR-SEL',
  );
  const modified = new MouseEvent('click', {
    bubbles: true,
    cancelable: true,
    ctrlKey: true,
  });
  window.addEventListener(
    'click',
    (e) => {
      expect(e.defaultPrevented).toBe(false);
      e.preventDefault();
    },
    { once: true },
  );
  link.dispatchEvent(modified);
  expect(location.pathname).toBe('/inbox');
  act(() => invalidate());
  act(() => invalidate());
  expect(source.load.mock.calls[1]![0].aborted).toBe(true);
  await act(async () => pending[2]!([{ ...unread, read: true }]));
  await act(async () => pending[1]!([unread]));
  expect(host.textContent).not.toContain('Unread');
  expect(host.textContent).toContain('Seoul festival');
  // Server snapshot after unfavourite.
  act(() => invalidate());
  await act(async () => pending[3]!([]));
  expect(host.textContent).toContain('No event suggestions');
  act(() => invalidate());
  await act(async () =>
    root.render(
      <CustomerPortal
        session={{ ...login, sessionKey: 'other', suggestions: [] }}
      />,
    ),
  );
  expect(stop).toHaveBeenCalledOnce();
  await act(async () => pending[4]!([unread]));
  expect(host.textContent).not.toContain('Seoul festival');
});

test('failed history hides private results, offers retry and stops on loss of Premium', async () => {
  history.replaceState(null, '', '/inbox');
  const stop = vi.fn();
  const source = {
    load: vi
      .fn()
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValue(suggestions),
    subscribe: () => stop,
  };
  const session = { ...login, suggestionSource: source };
  await act(async () => root.render(<CustomerPortal session={session} />));
  expect(host.querySelector('[role=alert]')?.textContent).toContain(
    'Could not refresh',
  );
  await act(async () =>
    host.querySelector<HTMLButtonElement>('main button')!.click(),
  );
  expect(host.textContent).toContain('Seoul festival');
  await act(async () =>
    root.render(<CustomerPortal session={{ ...session, premium: false }} />),
  );
  expect(host.textContent).not.toContain('Seoul festival');
  expect(stop).toHaveBeenCalledTimes(2);
});

test('Inbox opens the exact order and falls back for unsupported references', async () => {
  history.replaceState(null, '', '/inbox');
  const ids = ['01', '02', '99'].map(
    (end) => '019af234-5100-7000-8d00-0000000000' + end,
  );
  ids.push('029af234-5100-7000-8d00-000000000099');
  const inboxSource = {
    load: async () =>
      [...ids, '../account', undefined].map((bookingId, i) => ({
        notificationId: String(i),
        bookingId,
        type: i === 1 ? 'REFUND_COMPLETED' : 'BOOKING_CONFIRMED',
      })),
    subscribe: () => () => {},
  };
  await act(async () =>
    root.render(<CustomerPortal session={{ ...login, inboxSource }} />),
  );
  const links = Array.from(
    host.querySelectorAll<HTMLAnchorElement>('article a'),
  );
  expect(links.map((a) => a.pathname)).toEqual([
    ...ids.map((id) => '/trips/' + id),
    '/trips',
    '/trips',
  ]);
  expect(links[0]!.textContent).toContain(ids[0]!.slice(-8));
  expect(links[1]!.textContent).toContain(ids[1]!.slice(-8));
  expect(links[2]!.textContent).toContain(ids[2]);
  expect(links[3]!.textContent).toContain(ids[3]);
  await act(async () => links[1]!.click());
  expect(host.textContent).toContain('Seoul Central Hotel');
  await act(async () => navigate('/trips/' + ids[2]));
  expect(host.textContent).toContain(
    'This order is not available to your account',
  );
  expect(host.textContent).not.toContain('Seoul Central Hotel');
});

test.each([
  '/admin/events',
  '/admin/events/019af234-5100-7000-8d00-000000000002/edit',
])('a final 401 returns admins to %s after sign-in', async (path) => {
  history.replaceState(null, '', path);
  const request = async () => new Response(null, { status: 401 });
  await act(async () =>
    root.render(
      <CustomerPortal session={{ ...login, admin: true, request }} />,
    ),
  );
  expect(host.querySelector('main a')?.getAttribute('href')).toBe(
    '/sign-in?' + new URLSearchParams({ returnTo: path }),
  );
  expect(host.textContent).not.toContain('administrator account');
});
test.each(['loading', 'unavailable'] as const)(
  'membership %s blocks private event reads',
  async (membershipCheck) => {
    history.replaceState(null, '', '/events/favourites');
    const request = vi.fn();
    await act(async () =>
      root.render(
        <CustomerPortal session={{ ...login, membershipCheck, request }} />,
      ),
    );
    expect(request).not.toHaveBeenCalled();
    expect(host.textContent).not.toContain('No events saved yet');
  },
);
