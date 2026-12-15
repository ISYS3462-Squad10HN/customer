import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { PortalLayout } from '../../../app/App';
import type { PortalPageProps, PortalPages } from '../../../app/App';
import { matchPortalRoute } from '../../../app/routes';
import type { PortalSession } from '../../../app/routes';
import {
  orderIdFromHref,
  TripsListRoute,
  TripsOrderRoute,
} from './TripsRoutes';

const id = '019af234-5100-7000-8d00-000000000002';
const service = { list: vi.fn(), detail: vi.fn() };
const customer: PortalSession = {
  status: 'signed-in',
  admin: false,
  premium: false,
};
const pages: PortalPages = {
  trips: (props: PortalPageProps) => (
    <TripsListRoute {...props} service={service} sessionKey="synthetic-login" />
  ),
  order: (props: PortalPageProps) => (
    <TripsOrderRoute
      {...props}
      service={service}
      sessionKey="synthetic-login"
    />
  ),
};

function render(href: string, session: PortalSession = customer) {
  return renderToStaticMarkup(
    <PortalLayout
      href={href}
      route={matchPortalRoute(href.split(/[?#]/)[0]!)}
      session={session}
      pages={pages}
    />,
  );
}

test('mounts Trips in the shared shell with its active navigation and a single main landmark', () => {
  const markup = render('/trips');
  expect(markup).toContain('href="/trips" aria-current="page"');
  expect(markup).toContain('<h1 tabindex="-1">My Trips</h1>');
  expect(markup).toContain('Loading bookings');
  expect(markup.match(/<main/g)).toHaveLength(1);
});

test('checkout/order links mount the owned read without fetching the three lists or fixture recovery', () => {
  const markup = render(`/trips/${id}?source=checkout#status`);
  expect(markup).toContain('href="/trips" aria-current="location"');
  expect(markup).toContain('Checking latest order status');
  expect(markup).toContain('Back to Trips');
  expect(markup).not.toContain('Loading bookings');
  expect(markup).not.toContain('Recent order');
});

test.each(['signed-out', 'checking', 'unavailable'] as const)(
  'the shared shell keeps order content behind its %s session boundary',
  (status) => {
    const markup = render(`/trips/${id}?source=inbox#status`, { status });
    expect(markup).not.toContain('Checking latest order status');
    expect(markup).not.toContain('Back to Trips');
    if (status === 'signed-out')
      expect(markup).toContain(
        `returnTo=%2Ftrips%2F${id}%3Fsource%3Dinbox%23status`,
      );
  },
);

test.each([
  '/trips/not-an-id',
  '/trips/../../account',
  '//elsewhere.invalid/trips/' + id,
  '/trips/' + id + '/review',
  '/trips/' + id + '%2fextra',
])('rejects an invalid or unrelated order link: %s', (href) => {
  expect(orderIdFromHref(href)).toBeUndefined();
});

test('accepts only the order path and preserves the CP ID across query, fragment and trailing slash', () => {
  expect(orderIdFromHref(`/trips/${id}?source=checkout#status`)).toBe(id);
  expect(orderIdFromHref(`/trips/${id}/`)).toBe(id);
  const markup = render('/trips/not-an-id');
  expect(markup).toContain('This order link is not valid');
  expect(markup).not.toContain('Checking latest order status');
});

test('opening a booking delegates to the shared router with the CP order ID', () => {
  const navigate = vi.fn();
  const view = TripsListRoute({
    href: '/trips',
    navigate,
    service,
    sessionKey: 'synthetic-login',
  });
  view.props.onBookingOpen(id);
  expect(navigate).toHaveBeenCalledWith(`/trips/${id}`);
});
