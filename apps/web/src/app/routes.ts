export type PortalSession =
  | {
      status: 'checking' | 'signed-out' | 'unavailable';
      /** Seconds until the session may be checked again, when too many checks are the reason. */
      retryAfter?: number;
    }
  | {
      status: 'signed-in';
      admin: boolean;
      premium: boolean;
      membershipCheck?: 'loading' | 'unavailable';
    };

export const primaryNavigation = [
  { id: 'search', label: 'Search', href: '/search' },
  { id: 'trips', label: 'Trips', href: '/trips' },
  { id: 'events', label: 'Events', href: '/events' },
  { id: 'inbox', label: 'Inbox', href: '/inbox' },
  { id: 'account', label: 'Account', href: '/account' },
] as const;

type Access = 'public' | 'account' | 'premium' | 'premium-or-admin' | 'admin';
type Section = (typeof primaryNavigation)[number]['id'];
type RouteDefinition = {
  id: string;
  path: string | RegExp;
  title: string;
  section?: Section;
  access: Access;
};

const routes = [
  {
    id: 'releases',
    path: '/releases',
    title: 'Release history',
    access: 'public',
  },
  {
    id: 'privacy',
    path: '/privacy',
    title: 'Privacy Policy',
    access: 'public',
  },
  {
    id: 'terms',
    path: '/terms',
    title: 'Terms of Service',
    access: 'public',
  },
  {
    id: 'home',
    path: '/',
    title: 'Customer Portal',
    section: 'search',
    access: 'public',
  },
  {
    id: 'search',
    path: '/search',
    title: 'Search',
    section: 'search',
    access: 'public',
  },
  {
    id: 'providerRooms',
    path: /^\/providers\/[^/]+\/rooms$/,
    title: 'Available rooms',
    section: 'search',
    access: 'public',
  },
  {
    id: 'room',
    path: /^\/providers\/[^/]+\/rooms\/[^/]+$/,
    title: 'Room details',
    section: 'search',
    access: 'public',
  },
  {
    id: 'checkout',
    path: '/checkout',
    title: 'Checkout',
    section: 'search',
    access: 'account',
  },
  {
    id: 'trips',
    path: '/trips',
    title: 'My trips',
    section: 'trips',
    access: 'account',
  },
  {
    id: 'order',
    path: /^\/trips\/[^/]+$/,
    title: 'Order details',
    section: 'trips',
    access: 'account',
  },
  {
    id: 'writeReview',
    path: /^\/trips\/[^/]+\/review$/,
    title: 'Review your stay',
    section: 'trips',
    access: 'account',
  },
  {
    id: 'events',
    path: '/events',
    title: 'Regional events',
    section: 'events',
    access: 'account',
  },
  {
    id: 'favourites',
    path: '/events/favourites',
    title: 'Favourites',
    section: 'events',
    access: 'premium',
  },
  {
    id: 'event',
    path: /^\/events\/[^/]+$/,
    title: 'Event details',
    section: 'events',
    access: 'premium-or-admin',
  },
  {
    id: 'inbox',
    path: '/inbox',
    title: 'Inbox',
    section: 'inbox',
    access: 'account',
  },
  {
    id: 'account',
    path: '/account',
    title: 'Account',
    section: 'account',
    access: 'account',
  },
  {
    id: 'profile',
    path: '/account/profile',
    title: 'Profile',
    section: 'account',
    access: 'account',
  },
  {
    id: 'premium',
    path: '/account/premium',
    title: 'Premium membership',
    section: 'account',
    access: 'account',
  },
  {
    id: 'reviews',
    path: '/account/reviews',
    title: 'My reviews',
    section: 'account',
    access: 'account',
  },
  {
    id: 'review',
    path: /^\/account\/reviews\/[^/]+$/,
    title: 'My review',
    section: 'account',
    access: 'account',
  },
  {
    id: 'editReview',
    path: /^\/account\/reviews\/[^/]+\/edit$/,
    title: 'Edit review',
    section: 'account',
    access: 'account',
  },
  {
    id: 'signIn',
    path: '/sign-in',
    title: 'Sign in',
    section: 'account',
    access: 'public',
  },
  {
    id: 'register',
    path: '/register',
    title: 'Create account',
    section: 'account',
    access: 'public',
  },
  {
    id: 'activate',
    path: '/activate',
    title: 'Activate account',
    section: 'account',
    access: 'public',
  },
  {
    id: 'forgotPassword',
    path: '/forgot-password',
    title: 'Recover password',
    section: 'account',
    access: 'public',
  },
  {
    id: 'resetPassword',
    path: '/reset-password',
    title: 'Set new password',
    section: 'account',
    access: 'public',
  },
  {
    id: 'completeSignIn',
    path: '/sign-in/complete',
    title: 'Complete sign-in',
    section: 'account',
    access: 'public',
  },
  {
    id: 'adminEvents',
    path: '/admin/events',
    title: 'Manage regional events',
    section: 'account',
    access: 'admin',
  },
  {
    id: 'newEvent',
    path: '/admin/events/new',
    title: 'Create event',
    section: 'account',
    access: 'admin',
  },
  {
    id: 'editEvent',
    path: /^\/admin\/events\/[^/]+\/edit$/,
    title: 'Edit event',
    section: 'account',
    access: 'admin',
  },
] as const satisfies readonly RouteDefinition[];

export type RouteId = (typeof routes)[number]['id'];
export type PortalRoute = RouteDefinition & { id: RouteId };

export function matchPortalRoute(pathname: string): PortalRoute | undefined {
  const path = pathname.replace(/\/$/, '') || '/';
  return routes.find((route) =>
    typeof route.path === 'string'
      ? route.path === path
      : route.path.test(path),
  );
}

export function readPortalUrl(href: string | null): URL | undefined {
  if (
    !href?.startsWith('/') ||
    href.startsWith('//') ||
    href.includes('\\') ||
    /\s/.test(href)
  ) {
    return;
  }
  const url = new URL(href, 'https://roomscanner.invalid');
  return url.pathname.startsWith('//') ? undefined : url;
}

export function routeAccess(route: PortalRoute, session: PortalSession) {
  if (route.access === 'public') return 'allowed';
  if (session.status !== 'signed-in') return session.status;
  if (route.access === 'admin' && !session.admin) return 'forbidden';
  if (
    session.membershipCheck &&
    (route.access === 'premium' ||
      (route.access === 'premium-or-admin' && !session.admin))
  )
    return 'membership-check';
  if (route.access === 'premium' && !session.premium) return 'premium-required';
  if (
    route.access === 'premium-or-admin' &&
    !session.premium &&
    !session.admin
  ) {
    return 'premium-required';
  }
  return 'allowed';
}

export function signInHref(href: string) {
  return '/sign-in?' + new URLSearchParams({ returnTo: href });
}

/**
 * The page to show for an address. A signed-out visitor to a protected page gets the sign-in form,
 * which returns to that page.
 */
export function openHref(href: string, session: PortalSession) {
  const url = readPortalUrl(href);
  const route = url && matchPortalRoute(url.pathname);
  return route && routeAccess(route, session) === 'signed-out'
    ? signInHref(href)
    : href;
}

function requestedPage(href: string) {
  const requested = readPortalUrl(
    readPortalUrl(href)?.searchParams.get('returnTo') ?? null,
  );
  return {
    requested,
    route: requested && matchPortalRoute(requested.pathname),
  };
}

/** Carry only a recognised protected destination between the account forms. */
export function authSwitchHref(
  path: '/sign-in' | '/register' | '/forgot-password',
  href: string,
) {
  const { requested, route } = requestedPage(href);
  if (!requested || !route || route.access === 'public') return path;
  return (
    path +
    '?' +
    new URLSearchParams({
      returnTo: requested.pathname + requested.search + requested.hash,
    })
  );
}

/** The title of the protected page that a sign-in address returns to. */
export function signInDestination(href: string) {
  const { route } = requestedPage(href);
  return route && route.access !== 'public' ? route.title : undefined;
}

export function afterSignIn(href: string, session: PortalSession) {
  const { requested, route } = requestedPage(href);
  const access = route && routeAccess(route, session);
  if (
    requested &&
    route &&
    route.access !== 'public' &&
    // Without Premium, that page explains what it needs. Account would not.
    (access === 'allowed' ||
      access === 'membership-check' ||
      access === 'premium-required')
  ) {
    return requested.pathname + requested.search + requested.hash;
  }
  return '/account';
}
