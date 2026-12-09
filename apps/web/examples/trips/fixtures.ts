import type { Booking, BookingGroup } from '../../src/features/trips/model/booking.types';
import type { BookingService } from '../../src/features/trips/services/bookingService';
import { BookingReadError } from '../../src/features/trips/services/bookingService';

export type Scenario = 'normal' | 'empty' | 'unavailable' | 'unauthorized';
const sample = (suffix: string, fields: Partial<Booking>): Booking => ({
  bookingId: `019af234-5100-7000-8d00-0000000000${suffix}`,
  providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749', roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
  providerBookingId: null, checkInDate: '2027-01-12', checkOutDate: '2027-01-15', roomQuantity: 1,
  adults: 2, children: 0, status: 'PENDING_APPROVAL', paymentStatus: 'CAPTURED', currency: 'USD', amountMinor: 11475,
  reviewId: null, ...fields,
});
// Groups are assigned by the synthetic server, not computed from the browser clock.
const groups: Record<BookingGroup, Booking[]> = {
  PENDING_AND_ACTIVE: [
    sample('01', { providerName: 'Asakusa Sakura Homestay', roomName: 'Deluxe balcony twin', providerBookingId: '10b585c2-146d-4be1-aefb-bffe77ba0741' }),
    sample('02', { providerName: 'Seoul Central Hotel', roomName: 'Double room', status: 'CONFIRMED', paymentStatus: 'CAPTURED', currency: 'KRW', amountMinor: 149000, checkInDate: '2026-12-09', checkOutDate: '2026-12-11', reviewEligibleFrom: '2026-12-09' }),
    sample('03', { providerName: 'Kyoto Riverside Inn', status: 'CANCELLATION_REQUESTED', paymentStatus: 'RELEASED', amountMinor: 8950 }),
  ],
  NOT_REVIEWED: [sample('04', { providerName: 'Seoul Garden Hotel', status: 'CONFIRMED', paymentStatus: 'PAID_OUT', currency: 'KRW', amountMinor: 210000, checkInDate: '2026-12-01', checkOutDate: '2026-12-04', reviewEligibleFrom: '2026-12-01' })],
  PAST: [sample('05', { providerName: 'Tokyo Garden Hotel', status: 'CONFIRMED', paymentStatus: 'PAID_OUT', checkInDate: '2026-11-20', checkOutDate: '2026-11-23', reviewId: '019af234-5100-7000-8d00-000000000099' })],
};
const recent = [
  sample('06', { providerName: 'Seoul stay', status: 'REJECTED', paymentStatus: 'REFUND_PENDING', currency: 'KRW', amountMinor: 70000 }),
  sample('07', { providerName: 'Tokyo stay', status: 'RECONCILING_PAYMENT', paymentStatus: 'PROCESSING', amountMinor: 5500 }),
  sample('08', { providerName: 'Busan stay', status: 'CANCELLED_BY_PROVIDER', paymentStatus: 'REFUND_FAILED', currency: 'KRW', amountMinor: 90000 }),
  sample('09', { providerName: 'Kyoto stay', status: 'RECONCILING_DISPATCH', paymentStatus: 'CAPTURED' }),
];
export function fixtureService(scenario: Scenario, confirmed = () => false): BookingService {
  function snapshot(booking: Booking): Booking {
    return booking === groups.PENDING_AND_ACTIVE[0] && confirmed()
      ? { ...booking, status: 'CONFIRMED', paymentStatus: 'CAPTURED' } : booking;
  }
  function check(signal: AbortSignal) {
    signal.throwIfAborted();
    if (scenario === 'unauthorized' || scenario === 'unavailable') throw new BookingReadError(scenario);
  }
  return {
    async list({ group, cursor, signal }) {
      check(signal);
      if (scenario === 'empty') return { items: [], nextCursor: null };
      const rows = groups[group];
      if (cursor !== null && cursor !== `${group}:2`) throw new BookingReadError('invalid');
      const start = cursor === null ? 0 : 2;
      return { items: rows.slice(start, start + 2).map(snapshot), nextCursor: start + 2 < rows.length ? `${group}:2` : null };
    },
    async detail(id, signal) {
      check(signal);
      const found = [...Object.values(groups).flat(), ...recent].find(row => row.bookingId === id);
      if (!found || scenario === 'empty') throw new BookingReadError('not-found');
      return snapshot(found);
    },
    async recent(signal) { check(signal); return scenario === 'empty' ? [] : recent; },
  };
}
