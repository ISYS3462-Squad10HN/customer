import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import type { Booking } from '../model/booking.types';
import { TripGroupTabs } from './TripGroupTabs';
import { TripList } from './TripList';
import { BookingStates } from './BookingStates';
import { ReadStatus } from './ReadStatus';
import { finishPageFocus, nextTripsScope, TripsPage } from '../pages/TripsPage';
import { createBookingService } from '../services/bookingService';

const order: Booking = {
  bookingId: '019af234-5100-7000-8d00-000000000002',
  providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
  roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-13',
  roomQuantity: 1,
  adults: 2,
  children: 0,
  status: 'REJECTED',
  paymentStatus: 'REFUND_PENDING',
  currency: 'KRW',
  amountMinor: 55000,
};
test('renders all groups as keyboard-operable native buttons', () => {
  const markup = renderToStaticMarkup(
    <TripGroupTabs group="NOT_REVIEWED" onChange={vi.fn()} />,
  );
  expect(markup).toContain('Pending and active');
  expect(markup).toContain('Not reviewed');
  expect(markup).toContain('Past');
  expect(markup).toMatch(/aria-pressed="true"[^>]*>Not reviewed/);
});
test('shows a rejected booking and pending refund independently', () => {
  const markup = renderToStaticMarkup(
    <TripList bookings={[order]} onOpen={vi.fn()} />,
  );
  expect(markup).toContain('Rejected by provider');
  expect(markup).toContain('Refund pending');
  expect(markup).toContain('KRW');
  expect(markup).toContain(
    `aria-label="View order status ${order.bookingId.slice(-8)}"`,
  );
  // The full ID identifies the focus destination in the DOM, not visible text.
  expect(markup.replace(/<[^>]+>/g, '')).not.toContain(order.bookingId);
  expect(markup).not.toContain('Pay again');
});
test('distinguishes orders with the same short reference, including mixed case IDs', () => {
  const first = { ...order, bookingId: '019af234-5100-7000-8d00-0000abcdef01' };
  const second = {
    ...order,
    bookingId: '019af234-5100-7000-8d00-0001ABCDEF01',
  };
  const markup = renderToStaticMarkup(
    <TripList bookings={[first, second, order]} onOpen={vi.fn()} />,
  );
  for (const reference of [
    first.bookingId,
    second.bookingId,
    order.bookingId.slice(-8),
  ]) {
    expect(markup).toContain(`aria-label="View order status ${reference}"`);
    expect(markup).toContain(`<p>Order ${reference}</p>`);
  }
});
test.each([
  ['REJECTED', 'FAILED', 'Booking not submitted'],
  ['REJECTED', 'REFUNDED', 'Rejected by provider'],
  ['REJECTED', 'REFUND_FAILED', 'Rejected by provider'],
  ['RECONCILING_PAYMENT', 'PROCESSING', 'Checking payment outcome'],
] as const)('%s with payment %s reads "%s"', (status, paymentStatus, label) => {
  const booking: Booking = { ...order, status, paymentStatus };
  for (const view of [
    <TripList key="list" bookings={[booking]} onOpen={vi.fn()} />,
    <BookingStates key="details" booking={booking} />,
  ]) {
    const markup = renderToStaticMarkup(view);
    for (const text of [
      'Booking not submitted',
      'Rejected by provider',
      'Checking payment outcome',
    ])
      expect(markup.includes(text)).toBe(text === label);
  }
});
test.each(['unauthorized', 'not-found', 'unavailable', 'invalid'] as const)(
  'renders safe %s state',
  (error) => {
    const markup = renderToStaticMarkup(
      <ReadStatus error={error} retry={vi.fn()} />,
    );
    expect(markup).toContain('role="alert"');
    if (error === 'unauthorized' || error === 'not-found')
      expect(markup).not.toContain('>Retry<');
    else expect(markup).toContain('>Retry<');
  },
);
test('initial view distinguishes missing recent integration from an empty response', () => {
  const service = { list: vi.fn(), detail: vi.fn() };
  const markup = renderToStaticMarkup(
    <TripsPage service={service} initialBookingId={order.bookingId} />,
  );
  expect(markup).toContain('My trips');
  expect(markup).toContain('Loading bookings');
  expect(markup).toContain('Checking latest order status');
  expect(markup).toContain('Some orders with pending payments');
  expect(markup).not.toContain('No bookings in this group');
});

test('fresh session without recovery IDs does not offer another payment or claim complete recovery', () => {
  const get = vi.fn();
  const service = createBookingService(get);
  const markup = renderToStaticMarkup(<TripsPage service={service} />);
  expect(service.recent).toBeUndefined();
  expect(get).not.toHaveBeenCalled(); // Static render performs no network requests.
  expect(markup).toContain('check the original order status');
  expect(markup).toContain('Don’t pay again.');
  expect(markup).not.toContain('Order details');
  expect(markup).not.toContain('Refresh updates');
  expect(markup).not.toContain('No recent order updates');
  expect(markup).not.toContain('Pay again');
});

test('missing or non-owned order shows only the generic unavailable message', () => {
  const markup = renderToStaticMarkup(
    <ReadStatus error="not-found" retry={vi.fn()} />,
  );
  expect(markup).toContain('This order is not available to your account.');
  expect(markup).not.toContain(order.bookingId);
  expect(markup).not.toContain('Refund pending');
  expect(markup).not.toContain('>Retry<');
});

test('pagination sends focus to the first new booking only when the paging button still owns focus', () => {
  const control = { focus: vi.fn() };
  const firstNew = { focus: vi.fn() };
  const heading = { focus: vi.fn() };
  finishPageFocus(control, control, firstNew, heading, true);
  finishPageFocus(control, control, firstNew, heading, false);
  expect(firstNew.focus).toHaveBeenCalledTimes(2);
  expect(heading.focus).not.toHaveBeenCalled();

  finishPageFocus(heading, control, firstNew, heading, false);
  finishPageFocus(null, null, firstNew, heading, false);
  expect(firstNew.focus).toHaveBeenCalledTimes(2);

  finishPageFocus(control, control, undefined, heading, true);
  expect(heading.focus).not.toHaveBeenCalled();
  finishPageFocus(control, control, undefined, heading, false);
  expect(heading.focus).toHaveBeenCalledTimes(1);
  finishPageFocus(control, control, undefined, null, false);
});

test('session identity or transport replacement resets the entire view generation', () => {
  const service = { list: vi.fn(), detail: vi.fn() };
  const original = { service, sessionKey: 'synthetic-login-a', generation: 0 };
  expect(nextTripsScope(original, service, original.sessionKey)).toBe(original);
  const replacement = nextTripsScope(original, service, 'synthetic-login-b');
  expect(replacement.generation).toBe(1);
  expect(
    nextTripsScope(replacement, service, 'synthetic-login-a').generation,
  ).toBe(2);
  expect(
    nextTripsScope(replacement, { ...service }, replacement.sessionKey)
      .generation,
  ).toBe(2);
});

test('renders untrusted property names as text, without executable markup', () => {
  const hostile = {
    ...order,
    providerName: '<script>bad()</script>',
    roomName: '<img src=x onerror=bad()>',
  };
  const markup = renderToStaticMarkup(
    <TripList bookings={[hostile]} onOpen={vi.fn()} />,
  );
  expect(markup).toContain('&lt;script&gt;');
  expect(markup).toContain('&lt;img');
  expect(markup).not.toContain('<script>');
  expect(markup).not.toContain('<img');
});
