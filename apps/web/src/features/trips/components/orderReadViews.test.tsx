import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { TripDetails } from './TripDetails';
import { RecentOrderUpdates } from './RecentOrderUpdates';
import { useBookingRead, useRecentOrders } from '../hooks/useBookingRead';
import type { Booking } from '../model/booking.types';

vi.mock('../hooks/useBookingRead', () => ({ useBookingRead: vi.fn(), useRecentOrders: vi.fn() }));
const service = { list: vi.fn(), detail: vi.fn(), recent: vi.fn() };
const order: Booking = {
  bookingId: '019af234-5100-7000-8d00-000000000002', providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
  roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994', checkInDate: '2027-01-12', checkOutDate: '2027-01-13',
  roomQuantity: 1, adults: 2, children: 0, status: 'RECONCILING_PAYMENT', paymentStatus: 'PROCESSING',
  currency: 'USD', amountMinor: 5500, providerBookingId: null,
};
test('known CP order exposes separate processing states and no new payment', () => {
  vi.mocked(useBookingRead).mockReturnValue({ value: order, loading: false, error: undefined, retry: vi.fn() });
  const markup = renderToStaticMarkup(<TripDetails id={order.bookingId} service={service} onClose={vi.fn()} onUnauthorized={vi.fn()} />);
  expect(markup).toContain(order.bookingId);
  expect(markup).toContain('Not yet assigned');
  expect(markup).toContain('Checking payment outcome');
  expect(markup).toContain('Processing');
  expect(markup).not.toContain('Payment failed');
  expect(markup).toContain('Refresh order status');
  expect(markup).not.toContain('Pay again');
});
test('denied details render no resource content', () => {
  vi.mocked(useBookingRead).mockReturnValue({ value: undefined, loading: false, error: 'not-found', retry: vi.fn() });
  const markup = renderToStaticMarkup(<TripDetails id={order.bookingId} service={service} onClose={vi.fn()} onUnauthorized={vi.fn()} />);
  expect(markup).toContain('This order is not available to your account.');
  expect(markup).not.toContain(order.bookingId);
  expect(markup).not.toContain('CP order ID');
});
test('recent fixture results, empty and errors remain distinct', () => {
  const render = () => renderToStaticMarkup(<RecentOrderUpdates service={service} onOpen={vi.fn()} onUnauthorized={vi.fn()} />);
  vi.mocked(useRecentOrders).mockReturnValue({ value: [order], loading: false, error: undefined, retry: vi.fn() });
  const processing = render();
  expect(processing).toContain('Checking payment outcome');
  expect(processing).toContain('Processing');
  expect(processing).not.toContain('Payment failed');
  expect(processing).not.toContain('Pay again');
  vi.mocked(useRecentOrders).mockReturnValue({ value: [], loading: false, error: undefined, retry: vi.fn() });
  expect(render()).toContain('No recent order updates.');
  vi.mocked(useRecentOrders).mockReturnValue({ value: undefined, loading: false, error: 'unavailable', retry: vi.fn() });
  const markup = render();
  expect(markup).toContain('Booking information is temporarily unavailable.');
  expect(markup).not.toContain('No recent order updates.');
});
