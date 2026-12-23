import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { focusBeforeRefresh, TripDetails } from './TripDetails';
import { RecentOrderUpdates } from './RecentOrderUpdates';
import { useBookingRead, useRecentOrders } from '../hooks/useBookingRead';
import type { Booking } from '../model/booking.types';

vi.mock('../hooks/useBookingRead', () => ({
  useBookingRead: vi.fn(),
  useRecentOrders: vi.fn(),
}));
const service = { list: vi.fn(), detail: vi.fn(), recent: vi.fn() };
const order: Booking = {
  bookingId: '019af234-5100-7000-8d00-000000000002',
  providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
  roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-13',
  roomQuantity: 1,
  adults: 2,
  children: 0,
  status: 'RECONCILING_PAYMENT',
  paymentStatus: 'PROCESSING',
  currency: 'USD',
  amountMinor: 5500,
  providerBookingId: null,
};
test('known CP order exposes separate processing states and no new payment', () => {
  vi.mocked(useBookingRead).mockReturnValue({
    value: order,
    loading: false,
    error: undefined,
    retry: vi.fn(),
  });
  const markup = renderToStaticMarkup(
    <TripDetails
      id={order.bookingId}
      service={service}
      onClose={vi.fn()}
      onUnauthorized={vi.fn()}
    />,
  );
  expect(markup).toContain(order.bookingId);
  expect(markup).toContain('Not yet assigned');
  expect(markup).toContain('Checking payment outcome');
  expect(markup).toContain('Processing');
  expect(markup).not.toContain('Payment failed');
  expect(markup).toContain('Refresh order status');
  expect(markup).not.toContain('Pay again');
});

test.each<{
  scenario: string;
  fields: Partial<Booking>;
  reference: string;
}>([
  {
    scenario: 'terminal payment failure before dispatch',
    fields: { status: 'REJECTED', paymentStatus: 'FAILED' },
    reference: 'Not applicable',
  },
  {
    scenario: 'provider rejection with a failed refund',
    fields: { status: 'REJECTED', paymentStatus: 'REFUND_FAILED' },
    reference: 'Not applicable',
  },
  {
    scenario: 'provider rejection with a completed refund',
    fields: { status: 'REJECTED', paymentStatus: 'REFUNDED' },
    reference: 'Not applicable',
  },
  {
    scenario: 'a paid order waiting for the provider',
    fields: { status: 'PENDING_APPROVAL', paymentStatus: 'CAPTURED' },
    reference: 'Not yet assigned',
  },
  {
    scenario: 'terminal failure with a known relay reference',
    fields: {
      status: 'REJECTED',
      paymentStatus: 'FAILED',
      pmsBookingId: 'relay-booking-123',
    },
    reference: 'Not yet assigned',
  },
  {
    scenario: 'terminal failure with a known provider reference',
    fields: {
      status: 'REJECTED',
      paymentStatus: 'FAILED',
      providerBookingId: 'provider-booking-123',
    },
    reference: 'provider-booking-123',
  },
])('displays the provider reference for $scenario', ({ fields, reference }) => {
  vi.mocked(useBookingRead).mockReturnValue({
    value: { ...order, ...fields },
    loading: false,
    error: undefined,
    retry: vi.fn(),
  });
  const markup = renderToStaticMarkup(
    <TripDetails
      id={order.bookingId}
      service={service}
      onClose={vi.fn()}
      onUnauthorized={vi.fn()}
    />,
  );
  expect(markup).toContain(`<dt>Provider booking ID</dt><dd>${reference}</dd>`);
  expect(markup).toContain(order.bookingId);
});

test('denied details render no resource content', () => {
  vi.mocked(useBookingRead).mockReturnValue({
    value: undefined,
    loading: false,
    error: 'not-found',
    retry: vi.fn(),
  });
  const markup = renderToStaticMarkup(
    <TripDetails
      id={order.bookingId}
      service={service}
      onClose={vi.fn()}
      onUnauthorized={vi.fn()}
    />,
  );
  expect(markup).toContain('This order is not available to your account.');
  expect(markup).not.toContain(order.bookingId);
  expect(markup).not.toContain('CP order ID');
});
test('recent fixture results, empty and errors remain distinct', () => {
  const render = () =>
    renderToStaticMarkup(
      <RecentOrderUpdates
        service={service}
        onOpen={vi.fn()}
        onUnauthorized={vi.fn()}
      />,
    );
  vi.mocked(useRecentOrders).mockReturnValue({
    value: [order],
    loading: false,
    error: undefined,
    retry: vi.fn(),
  });
  const processing = render();
  expect(processing).toContain(
    'Fixture only. Recent-order discovery is not connected to Commerce.',
  );
  expect(processing).toContain('<h2 tabindex="-1">Recent order updates</h2>');
  expect(processing).toContain('Checking payment outcome');
  expect(processing).toContain('Processing');
  expect(processing).not.toContain('Payment failed');
  expect(processing).not.toContain('Pay again');
  vi.mocked(useRecentOrders).mockReturnValue({
    value: [],
    loading: false,
    error: undefined,
    retry: vi.fn(),
  });
  expect(render()).toContain('No recent order updates.');
  vi.mocked(useRecentOrders).mockReturnValue({
    value: undefined,
    loading: false,
    error: 'unavailable',
    retry: vi.fn(),
  });
  const markup = render();
  expect(markup).toContain('Booking information is temporarily unavailable.');
  expect(markup).not.toContain('No recent order updates.');
});

test('moves focus to the persistent heading before discarding the previous booking', () => {
  const calls: string[] = [];
  const heading = {
    focus: vi.fn(() => {
      calls.push('focus');
    }),
  };
  const retry = vi.fn(() => {
    calls.push('retry');
  });
  focusBeforeRefresh(heading, retry);
  expect(calls).toEqual(['focus', 'retry']);
  focusBeforeRefresh(null, retry);
  expect(retry).toHaveBeenCalledTimes(2);
});

test('the details heading stays available during a fresh read without stale order data', () => {
  vi.mocked(useBookingRead).mockReturnValue({
    value: undefined,
    loading: true,
    error: undefined,
    retry: vi.fn(),
  });
  const markup = renderToStaticMarkup(
    <TripDetails
      id={order.bookingId}
      service={service}
      onClose={vi.fn()}
      onUnauthorized={vi.fn()}
    />,
  );
  expect(markup).toContain('<h2 tabindex="-1">Order details</h2>');
  expect(markup).toContain('Checking latest order status');
  expect(markup).not.toContain(order.bookingId);
  expect(markup).not.toContain('Refresh order status');
});

test('customer detail retains the CP and owner booking references but omits internal relay and room identifiers', () => {
  const booking = {
    ...order,
    status: 'CONFIRMED' as const,
    paymentStatus: 'CAPTURED' as const,
    providerBookingId: '019af234-5100-7000-8d00-000000000099',
    pmsBookingId: 'synthetic-relay-reference',
  };
  vi.mocked(useBookingRead).mockReturnValue({
    value: booking,
    loading: false,
    error: undefined,
    retry: vi.fn(),
  });
  const markup = renderToStaticMarkup(
    <TripDetails
      id={booking.bookingId}
      service={service}
      onClose={vi.fn()}
      onUnauthorized={vi.fn()}
    />,
  );
  expect(markup).toContain(booking.bookingId);
  expect(markup).toContain(booking.providerBookingId);
  expect(markup).not.toContain(booking.pmsBookingId);
  expect(markup).not.toContain(booking.roomId);
});

test('shows retained order status without exposing actions after an invalid refresh', () => {
  const renderReviewEntry = vi.fn();
  vi.mocked(useBookingRead).mockReturnValue({
    value: undefined,
    retainedValue: order,
    loading: false,
    error: 'invalid',
    retry: vi.fn(),
  });
  const markup = renderToStaticMarkup(
    <TripDetails
      id={order.bookingId}
      service={service}
      onClose={vi.fn()}
      onUnauthorized={vi.fn()}
      renderReviewEntry={renderReviewEntry}
    />,
  );
  expect(markup).toContain('Showing the last valid order status.');
  expect(markup).toContain('Checking payment outcome');
  expect(markup).not.toContain('Refresh order status');
  expect(renderReviewEntry).not.toHaveBeenCalled();
});
