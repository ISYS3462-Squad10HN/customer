import { expect, test } from 'vitest';
import { formatBookingMoney } from './bookingMoney';
import { bookingLabels, paymentLabels, reviewStatus } from './bookingStatus';
import { bookingStatuses, paymentStatuses } from './booking.types';
import { BookingReadError, decodeBooking } from '../services/bookingService';

const example = {
  bookingId: '019af234-5100-7000-8d00-000000000002',
  providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
  roomId: '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-15',
  roomQuantity: 1,
  adults: 2,
  children: 0,
  status: 'RECONCILING_PAYMENT',
  paymentStatus: 'PROCESSING',
  currency: 'USD',
  amountMinor: 11475,
} as const;

test('formats exact quoted minor units including zero- and three-decimal currencies', () => {
  expect(formatBookingMoney('USD', 11475)).toMatch(/USD\s114\.75/);
  expect(formatBookingMoney('KRW', 114750)).toMatch(/KRW\s114,750$/);
  expect(formatBookingMoney('KWD', 1234)).toMatch(/KWD\s1\.234/);
  expect(formatBookingMoney('USD', Number.MAX_SAFE_INTEGER)).toMatch(
    /90,071,992,547,409\.91/,
  );
  expect(() => formatBookingMoney('USD', -1)).toThrow();
  expect(() => formatBookingMoney('usd', 10)).toThrow();
});
test('maps all states independently and never treats a capture as confirmation', () => {
  for (const status of bookingStatuses)
    expect(bookingLabels[status]).toBeTruthy();
  for (const status of paymentStatuses)
    expect(paymentLabels[status]).toBeTruthy();
  expect(bookingLabels.RECONCILING_DISPATCH).not.toContain('Confirmed');
  expect(paymentLabels.CAPTURED).toBe('Captured');
  expect(paymentLabels.REFUND_FAILED).toBe('Refund failed');
});
test('accepts unresolved order without owner ID and ignores legacy USD values', () => {
  expect(decodeBooking({ ...example, providerBookingId: null }).bookingId).toBe(
    example.bookingId,
  );
  expect(
    decodeBooking({ ...example, currency: 'KRW', totalUsd: 50 }).currency,
  ).toBe('KRW');
  expect(() =>
    decodeBooking({ ...example, status: 'SOMETHING_NEW' }),
  ).toThrow();
  expect(() =>
    decodeBooking({ ...example, checkInDate: '2027-02-30' }),
  ).toThrow();
  expect(() =>
    decodeBooking({ ...example, paymentStatus: 'CAPTURED' }),
  ).toThrow();
  expect(() => decodeBooking({ ...example, amountMinor: 0.1 })).toThrow();
});
test('review date is informational, not a browser eligibility decision', () => {
  const booking = decodeBooking({
    ...example,
    status: 'CONFIRMED',
    paymentStatus: 'CAPTURED',
    reviewEligibleFrom: '2027-01-12',
  });
  expect(reviewStatus(booking)).toContain(
    'Eligibility must be checked by Reviews',
  );
  expect(reviewStatus({ ...booking, status: 'CANCELLED_BY_PROVIDER' })).toBe(
    'Review availability not established',
  );
  expect(reviewStatus({ ...booking, reviewId: example.bookingId })).toBe(
    'Review recorded',
  );
});

test('rejects a currency code containing a trailing newline', () => {
  expect(() => formatBookingMoney('USD\n', 100)).toThrow(RangeError);
});

test('decodes captured recovery states without changing the quoted order and price', () => {
  const pending = decodeBooking(example);
  for (const status of ['RECONCILING_DISPATCH', 'AWAITING_PROVIDER']) {
    const paid = decodeBooking({
      ...example,
      status,
      paymentStatus: 'CAPTURED',
    });
    expect(paid).toMatchObject({
      bookingId: pending.bookingId,
      currency: pending.currency,
      amountMinor: pending.amountMinor,
      status,
      paymentStatus: 'CAPTURED',
    });
  }
  expect(() =>
    decodeBooking({ ...example, status: 'RECONCILING_DISPATCH' }),
  ).toThrow(BookingReadError);
});
