// @vitest-environment jsdom
import { act, type ComponentProps } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { App, PortalLayout } from './App';
import { navigate } from './navigation';
import { matchPortalRoute, primaryNavigation } from './routes';
import type { PortalSession } from './routes';

test('renders the portal landmark and title', () => {
  const markup = renderToStaticMarkup(<App />);

  expect(markup).toContain('<main');
  expect(markup).toContain('<h1>Customer Portal</h1>');
  expect(markup).toContain('Find your next stay.');
});

test('renders a keyboard skip link and the five shared navigation destinations', () => {
  const markup = renderToStaticMarkup(<App session={customer} />);
  expect(markup).toContain('href="#portal-content"');
  expect(markup).toContain(
    '<main class="portal-main" id="portal-content" tabindex="-1">',
  );
  expect(markup).toContain('aria-label="Primary"');
  const page = new DOMParser().parseFromString(markup, 'text/html');
  const links = [...page.querySelectorAll('header nav a')];
  expect(links.map((link) => link.getAttribute('href'))).toEqual(
    primaryNavigation.map((link) => link.href),
  );
  expect(links.map((link) => link.textContent)).toEqual(
    primaryNavigation.map((link) => link.label),
  );
  for (const link of links) {
    expect(link.querySelector('svg')?.getAttribute('aria-hidden')).toBe('true');
    expect(link.querySelector('svg')?.getAttribute('focusable')).toBe('false');
  }
});

const customer: PortalSession = {
  status: 'signed-in',
  admin: false,
  premium: false,
};
const admin: PortalSession = { ...customer, admin: true };

test.each(['signed-out', 'checking', 'unavailable'] as const)(
  'shows only Search, Sign in and Sign up in primary navigation while %s',
  (status) => {
    const markup = renderPage('/sign-in?returnTo=%2Ftrips', {
      href: '/sign-in?returnTo=%2Ftrips',
      session: { status },
    });
    const page = new DOMParser().parseFromString(markup, 'text/html');
    const links = [...page.querySelectorAll('header nav a')];
    expect(links.map((link) => link.textContent)).toEqual([
      'Search',
      'Sign in',
      'Sign up',
    ]);
    expect(links[1]?.getAttribute('aria-current')).toBe('page');
    expect(links[2]?.getAttribute('href')).toBe('/register?returnTo=%2Ftrips');
    expect(page.querySelector('footer a[href="/trips"]')).toBeNull();
  },
);

function renderPage(
  href: string,
  props: ComponentProps<typeof PortalLayout> = { href },
) {
  const path = href.split('?')[0] ?? '/';
  return renderToStaticMarkup(
    <PortalLayout {...props} href={href} route={matchPortalRoute(path)} />,
  );
}

test.each(['/', '/account', '/missing'])(
  'renders one footer with the agreed portal links after the content at %s',
  (href) => {
    const markup = renderPage(href, {
      href,
      session: href === '/account' ? customer : undefined,
    });
    const page = new DOMParser().parseFromString(markup, 'text/html');
    expect(page.querySelectorAll('footer')).toHaveLength(1);
    const footer = page.querySelector('main + footer')!;
    expect(footer.querySelector('nav')?.getAttribute('aria-label')).toBe(
      'Footer',
    );
    expect(footer.querySelector('time, details')).toBeNull();
    const links = [...footer.querySelectorAll('a')];
    const expected =
      href === '/account'
        ? primaryNavigation
        : [
            primaryNavigation[0],
            { href: '/sign-in', label: 'Sign in' },
            { href: '/register', label: 'Sign up' },
          ];
    for (const item of expected)
      expect(footer.querySelector(`a[href="${item.href}"]`)?.textContent).toBe(
        item.label,
      );
    expect(footer.querySelector('a[href="/privacy"]')?.textContent).toBe(
      'Privacy Policy',
    );
    expect(footer.querySelector('a[href="/terms"]')?.textContent).toBe(
      'Terms of Service',
    );
    for (const link of links)
      expect(matchPortalRoute(link.getAttribute('href')!)).toBeDefined();
    if (href === '/account') {
      expect(footer.querySelector('[aria-current="page"]')?.textContent).toBe(
        'Account',
      );
    }
  },
);

test.each([
  ['/', '/search', 'location'],
  ['/search', '/search', 'page'],
  ['/trips/order-2', '/trips', 'location'],
  ['/account/profile', '/account/profile', 'page'],
])('marks one footer destination for %s', (href, destination, current) => {
  const page = new DOMParser().parseFromString(
    renderPage(href, { href, session: customer }),
    'text/html',
  );
  const active = page.querySelectorAll('footer a[aria-current]');
  expect(active).toHaveLength(1);
  expect(active[0]?.getAttribute('href')).toBe(destination);
  expect(active[0]?.getAttribute('aria-current')).toBe(current);
});

test.each([
  ['/releases', 'Release history', 'First published web build'],
  ['/privacy', 'Privacy Policy', 'Clearing browser data'],
  ['/terms', 'Terms of Service', 'Exploring the demo'],
])('%s is public and has a current footer link', (href, title, section) => {
  const page = new DOMParser().parseFromString(renderPage(href), 'text/html');
  expect(page.querySelector('main h1')?.textContent).toBe(title);
  expect(page.querySelector('main')?.textContent).toContain(section);
  expect(
    page.querySelector('footer [aria-current="page"]')?.getAttribute('href'),
  ).toBe(href);
  expect(page.querySelector('header a[aria-current]')).toBeNull();
});

test.each([
  ['/releases', 'Release history'],
  ['/privacy', 'Privacy Policy'],
  ['/terms', 'Terms of Service'],
])(
  'opens %s from the signed-out footer and focuses main',
  async (href, title) => {
    const host = document.createElement('div');
    document.body.append(host);
    const root = createRoot(host);
    const originalTitle = document.title;
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    try {
      history.replaceState(null, '', '/');
      await act(() => root.render(<App />));
      const link = host.querySelector<HTMLAnchorElement>(
        `footer a[href="${href}"]`,
      )!;
      link.focus();
      await act(() => link.click());
      expect(location.pathname).toBe(href);
      expect(document.title).toBe(`${title} · RoomScanner`);
      expect(document.activeElement).toBe(host.querySelector('main'));
      expect(link.getAttribute('aria-current')).toBe('page');

      const signIn = host.querySelector<HTMLAnchorElement>(
        'footer a[href="/sign-in"]',
      )!;
      await act(() => signIn.click());
      expect(location.pathname + location.search).toBe('/sign-in');
      expect(document.activeElement).toBe(host.querySelector('main'));
    } finally {
      act(() => root.unmount());
      host.remove();
      history.replaceState(null, '', '/');
      document.title = originalTitle;
      vi.unstubAllGlobals();
    }
  },
);

test('a tall page opened from the footer starts at its top', async () => {
  const host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  try {
    history.replaceState(null, '', '/account');
    await act(() => root.render(<App session={customer} />));
    const main = host.querySelector('main')!;
    const scroll = vi.fn();
    main.scrollIntoView = scroll;
    for (const href of ['/account/profile', '/releases']) {
      await act(() => navigate(href));
      expect(location.pathname).toBe(href);
      expect(document.activeElement).toBe(main);
      expect(scroll).toHaveBeenCalledExactlyOnceWith({
        block: 'start',
        behavior: 'instant',
      });
      scroll.mockClear();
    }
  } finally {
    act(() => root.unmount());
    host.remove();
    history.replaceState(null, '', '/');
    vi.unstubAllGlobals();
  }
});

test.each([
  ['header', '/search'],
  ['header', '/account'],
  ['footer', '/account'],
])(
  'activating the %s logo from %s opens Home and moves focus to main',
  async (landmark, href) => {
    const host = document.createElement('div');
    document.body.append(host);
    const root = createRoot(host);
    const originalTitle = document.title;
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    try {
      history.replaceState(null, '', href);
      const scroll = vi.fn();
      vi.stubGlobal('scrollY', 400);
      vi.stubGlobal('scrollTo', scroll);
      const session = href === '/account' ? customer : undefined;
      await act(() => root.render(<App session={session} />));
      const brand = host.querySelector<HTMLAnchorElement>(
        `${landmark} a[href="/"]`,
      )!;
      expect(brand.getAttribute('aria-label')).toBe('RoomScanner home');
      expect(brand.textContent).toBe('RoomScanner');
      const logo = brand.querySelector('img')!;
      expect(logo.getAttribute('src')).toBe('/brand/wordmark-light.svg');
      expect(logo.alt).toBe('');

      brand.focus();
      await act(() => logo.click());
      expect(location.pathname).toBe('/');
      expect(document.activeElement).toBe(host.querySelector('main'));
      expect(scroll).toHaveBeenCalledExactlyOnceWith({
        top: 0,
        behavior: 'instant',
      });

      const next = host.querySelector<HTMLAnchorElement>(
        session ? 'footer a[href="/trips"]' : 'footer a[href="/sign-in"]',
      )!;
      await act(() => next.click());
      expect(location.pathname).toBe(session ? '/trips' : '/sign-in');
      expect(next.getAttribute('aria-current')).toBe('page');
    } finally {
      act(() => root.unmount());
      host.remove();
      history.replaceState(null, '', '/');
      document.title = originalTitle;
      vi.unstubAllGlobals();
    }
  },
);

test('mounts the registered Discovery view with the original filter URL', () => {
  const href = '/search?cityCode=KR-SEL&rooms=2';
  const markup = renderPage(href, {
    href,
    pages: { search: ({ href }) => <h1>{href}</h1> },
  });
  expect(markup).toContain('href="/search" aria-current="page"');
  expect(markup).toContain('<h1>/search?cityCode=KR-SEL&amp;rooms=2</h1>');
});

test('marks the parent navigation destination for a detail route', () => {
  const markup = renderPage('/providers/p/rooms/r?cityCode=KR-SEL');
  expect(markup).toContain('href="/search" aria-current="location"');
  expect(markup).toContain('<h1>Room details</h1>');
});

test('renders a friendly missing-page state', () => {
  expect(renderPage('/not-a-route')).toContain('<h1>Page not found</h1>');
});

test('offers an encoded sign-in return to a protected order', () => {
  const markup = renderPage('/trips/order-2?source=inbox');
  expect(markup).toContain(
    'href="/sign-in?returnTo=%2Ftrips%2Forder-2%3Fsource%3Dinbox"',
  );
});

test('renders session loading and a retry action for an unavailable session', () => {
  const href = '/trips';
  expect(renderPage(href, { href, session: { status: 'checking' } })).toContain(
    'role="status">Checking your session',
  );
  expect(
    renderPage(href, {
      href,
      session: { status: 'unavailable' },
      retrySession: () => undefined,
    }),
  ).toContain('>Retry session check</button>');
});

test('shows admin destinations and content only to authorized accounts', () => {
  const href = '/admin/events';
  const pages = { adminEvents: () => <h1>Admin events view</h1> };
  expect(renderPage(href, { href, session: customer, pages })).toContain(
    'Access denied',
  );
  expect(renderPage(href, { href, session: customer, pages })).not.toContain(
    'Admin events view',
  );
  expect(renderPage(href, { href, session: admin, pages })).toContain(
    'Admin events view',
  );
  expect(
    renderPage('/account', { href: '/account', session: customer }),
  ).not.toContain('href="/admin/events"');
  expect(
    renderPage('/account', { href: '/account', session: admin }),
  ).toContain('href="/admin/events"');
});

test('groups the existing Account actions by purpose', () => {
  const href = '/account';
  const markup = renderPage(href, {
    href,
    session: admin,
    signOut: async () => true,
  });
  const page = new DOMParser().parseFromString(markup, 'text/html');
  const groups = [...page.querySelectorAll('main section[aria-labelledby]')];
  expect(groups.map((group) => group.querySelector('h2')?.textContent)).toEqual(
    ['Membership', 'Profile', 'Reviews', 'Administration'],
  );
  expect(groups[0]?.querySelector('a')?.getAttribute('href')).toBe(
    '/account/premium',
  );
  expect(groups[1]?.querySelector('a')?.getAttribute('href')).toBe(
    '/account/profile',
  );
  // Sign out ends the whole session, so it stands beside the page title and not in one group.
  const buttons = [...page.querySelectorAll('main button')];
  expect(buttons.map((button) => button.textContent)).toEqual(['Sign out']);
  expect(buttons[0]?.previousElementSibling?.outerHTML).toBe(
    '<h1>Account</h1>',
  );
  expect(groups[2]?.querySelector('a')?.getAttribute('href')).toBe(
    '/account/reviews',
  );
  expect(groups[3]?.querySelector('a')?.getAttribute('href')).toBe(
    '/admin/events',
  );
});

test('links from a locked event page to membership without blocking regular Inbox access', () => {
  const href = '/events/event-2';
  expect(renderPage(href, { href, session: customer })).toContain(
    'href="/account/premium"',
  );
  expect(
    renderPage('/inbox', {
      href: '/inbox',
      session: customer,
      pages: { inbox: () => <h1>Booking updates</h1> },
    }),
  ).toContain('Booking updates');
});

test('Trips and Events are landing targets for items added elsewhere', () => {
  const markup = renderToStaticMarkup(<App session={customer} />);
  expect(markup).toMatch(/href="\/trips"[^>]*data-fly-target="trips"/);
  expect(markup).toMatch(/href="\/events"[^>]*data-fly-target="favourites"/);
});

test('a published count appears on its nav link and pops when it changes', async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const { setBadge } = await import('../shared/headless/navBadges');
  const host = document.createElement('div');
  const root = createRoot(host);
  await act(async () => root.render(<App session={customer} />));
  const inbox = () => host.querySelector('a[href="/inbox"]')!;
  expect(inbox().querySelector('.portal-nav__badge')).toBeNull();
  await act(async () => setBadge('inbox', 2));
  const first = inbox().querySelector('.portal-nav__badge')!;
  expect(first.textContent).toContain('2');
  expect(first.className).toContain('rs-pop');
  expect(inbox().textContent).toContain('2 new');
  await act(async () => setBadge('inbox', 3));
  expect(inbox().querySelector('.portal-nav__badge')).not.toBe(first);
  await act(async () => setBadge('inbox', 123));
  const badge = inbox().querySelector('.portal-nav__badge')!;
  expect(badge.querySelector('[aria-hidden]')?.textContent).toBe('99+');
  expect(badge.querySelector('.rs-visually-hidden')?.textContent).toBe(
    '123 new',
  );
  await act(async () => setBadge('inbox', 0));
  expect(inbox().querySelector('.portal-nav__badge')).toBeNull();
  act(() => root.unmount());
  vi.unstubAllGlobals();
});

test('the current destination carries a sliding indicator', () => {
  const markup = renderPage('/trips');
  expect(markup).toContain('class="portal-nav rs-tabs"');
  expect(markup).toContain('rs-tabs__indicator');
});

test('Account indicator follows navigation and badge resizing on the same route', () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const observed = new Set<Element>();
  let resize = () => {};
  vi.stubGlobal(
    'ResizeObserver',
    class {
      constructor(callback: () => void) {
        resize = callback;
      }
      observe(element: Element) {
        observed.add(element);
      }
      disconnect() {
        observed.clear();
      }
    },
  );
  const host = document.createElement('div');
  const root = createRoot(host);
  try {
    act(() =>
      root.render(
        <PortalLayout
          href="/account"
          route={matchPortalRoute('/account')}
          session={customer}
        />,
      ),
    );
    const nav = host.querySelector<HTMLElement>('.portal-nav')!;
    const account = nav.querySelector<HTMLElement>('[aria-current]')!;
    expect(observed.has(nav)).toBe(true);
    expect(observed.has(nav.querySelector('a[href="/inbox"]')!)).toBe(true);
    for (const [viewport, x, width] of [
      [1440, 420, 90],
      [320, 238, 70],
      [320, 248, 70],
    ] as const) {
      Object.defineProperties(account, {
        offsetLeft: { configurable: true, value: x },
        offsetWidth: { configurable: true, value: width },
      });
      resize();
      const left = parseFloat(nav.style.getPropertyValue('--rs-tab-x'));
      const size = parseFloat(nav.style.getPropertyValue('--rs-tab-w'));
      expect([left, size]).toEqual([x, width]);
      expect(left + size).toBeLessThanOrEqual(viewport);
    }
  } finally {
    act(() => root.unmount());
    vi.unstubAllGlobals();
  }
  expect(observed.size).toBe(0);
});
