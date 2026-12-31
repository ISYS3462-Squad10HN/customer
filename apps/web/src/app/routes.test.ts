import { expect, test } from 'vitest';
import {
  afterSignIn,
  matchPortalRoute,
  readPortalUrl,
  routeAccess,
  signInHref,
} from './routes';
import type { PortalSession } from './routes';

const customer: PortalSession = {
  status: 'signed-in',
  admin: false,
  premium: false,
};
const premium: PortalSession = { ...customer, premium: true };
const admin: PortalSession = { ...customer, admin: true };

test.each([
  ['/', 'home'],
  ['/search', 'search'],
  ['/providers/provider-1/rooms/', 'providerRooms'],
  ['/providers/provider-1/rooms/room-2', 'room'],
  ['/trips/order-2/review', 'writeReview'],
  ['/events/favourites', 'favourites'],
  ['/events/event-2', 'event'],
  ['/admin/events/new', 'newEvent'],
  ['/admin/events/event-2/edit', 'editEvent'],
  ['/account/reviews/review-2/edit', 'editReview'],
  ['/trips/some/path', undefined],
  ['/providers//rooms', undefined],
])('matches %s to %s', (path, id) => {
  expect(matchPortalRoute(path)?.id).toBe(id);
});

test('separates public discovery, authenticated surfaces, Premium, and admin access', () => {
  const access = (path: string, session: PortalSession) =>
    routeAccess(matchPortalRoute(path)!, session);
  expect(access('/providers/provider-1/rooms', { status: 'signed-out' })).toBe(
    'allowed',
  );
  expect(access('/trips', { status: 'signed-out' })).toBe('signed-out');
  expect(access('/inbox', { status: 'checking' })).toBe('checking');
  expect(access('/checkout', { status: 'unavailable' })).toBe('unavailable');
  expect(access('/events', customer)).toBe('allowed');
  expect(access('/inbox', customer)).toBe('allowed');
  expect(access('/events/event-2', customer)).toBe('premium-required');
  expect(access('/events/event-2', admin)).toBe('allowed');
  expect(access('/events/favourites', admin)).toBe('premium-required');
  expect(access('/events/favourites', premium)).toBe('allowed');
  expect(access('/admin/events', premium)).toBe('forbidden');
  expect(access('/admin/events', admin)).toBe('allowed');
});

test('restores an owned route path, query and fragment after sign-in', () => {
  const requested = '/trips/order-2?source=inbox#status';
  expect(afterSignIn(signInHref(requested), customer)).toBe(requested);
  expect(afterSignIn(signInHref('/admin/events'), admin)).toBe('/admin/events');
  expect(afterSignIn(signInHref('/admin/events'), customer)).toBe('/account');
});

test.each([
  'https://example.com/trips',
  '//example.com/trips',
  '/\\example.com/trips',
  '/admin/events',
  '/missing',
  '/sign-in?returnTo=/account',
  '/trips?q=a b',
])('uses Account when sign-in cannot resume %s', (requested) => {
  expect(afterSignIn(signInHref(requested), customer)).toBe('/account');
});

test.each(['/events/favourites?city=Seoul', '/events/festival'])(
  'CP-EVENT-S01: without Premium, sign-in opens %s, which explains what it needs',
  (requested) => {
    expect(afterSignIn(signInHref(requested), customer)).toBe(requested);
    const { pathname } = readPortalUrl(requested)!;
    expect(routeAccess(matchPortalRoute(pathname)!, customer)).toBe(
      'premium-required',
    );
  },
);

test('reads the browser href without changing search criteria', () => {
  const href = '/search?city=Seoul&cityCode=KR-SEL';
  expect(readPortalUrl(href)?.search).toBe('?city=Seoul&cityCode=KR-SEL');
  expect(afterSignIn('/sign-in', customer)).toBe('/account');
});

test.each(['/events/favourites', '/events/festival'])(
  'returns Standard customers to the membership explanation for %s',
  (path) => {
    expect(afterSignIn(signInHref(path), customer)).toBe(path);
    expect(routeAccess(matchPortalRoute(path)!, customer)).toBe(
      'premium-required',
    );
  },
);
