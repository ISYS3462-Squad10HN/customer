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
// Synthetic Commerce data carries property zones separately from the browser Booking DTO.
const stays = [
  { zone: 'Asia/Tokyo', booking: sample('01', { providerName: 'Asakusa Sakura Homestay', roomName: 'Deluxe balcony twin', providerBookingId: '10b585c2-146d-4be1-aefb-bffe77ba0741' }) },
  { zone: 'Asia/Seoul', booking: sample('02', { providerName: 'Seoul Central Hotel', roomName: 'Double room', status: 'CONFIRMED', paymentStatus: 'CAPTURED', currency: 'KRW', amountMinor: 149000, checkInDate: '2026-12-09', checkOutDate: '2026-12-11', reviewEligibleFrom: '2026-12-09' }) },
  { zone: 'Asia/Tokyo', booking: sample('03', { providerName: 'Kyoto Riverside Inn', status: 'CANCELLATION_REQUESTED', paymentStatus: 'RELEASED', amountMinor: 8950 }) },
  { zone: 'Asia/Seoul', booking: sample('04', { providerName: 'Seoul Garden Hotel', status: 'CONFIRMED', paymentStatus: 'PAID_OUT', currency: 'KRW', amountMinor: 210000, checkInDate: '2026-12-01', checkOutDate: '2026-12-04', reviewEligibleFrom: '2026-12-01' }) },
  { zone: 'Asia/Tokyo', booking: sample('05', { providerName: 'Tokyo Garden Hotel', status: 'CONFIRMED', paymentStatus: 'PAID_OUT', checkInDate: '2026-11-20', checkOutDate: '2026-11-23', reviewId: '019af234-5100-7000-8d00-000000000099' }) },
];
function localDate(instant: Date, zone: string): string {
  const parts = new Intl.DateTimeFormat('en', { timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit' }).formatToParts(instant);
  const part = (type: string) => parts.find(value => value.type === type)?.value;
  return `${part('year')}-${part('month')}-${part('day')}`;
}
/** Synthetic server only. The production UI must consume Commerce's groups. */
function fixtureGroup(booking: Booking, today: string): BookingGroup | null {
  const paid = booking.paymentStatus === 'CAPTURED' || booking.paymentStatus === 'RELEASED' || booking.paymentStatus === 'PAID_OUT';
  if (paid && today <= booking.checkOutDate) return 'PENDING_AND_ACTIVE';
  // Do not infer a final reservation outcome merely because a date passed.
  if (paid && booking.status === 'CONFIRMED' && today > booking.checkOutDate) {
    return booking.reviewId ? 'PAST' : 'NOT_REVIEWED';
  }
  return null;
}
const recent = [
  sample('06', { providerName: 'Seoul stay', status: 'REJECTED', paymentStatus: 'REFUND_PENDING', currency: 'KRW', amountMinor: 70000 }),
  sample('07', { providerName: 'Tokyo stay', status: 'RECONCILING_PAYMENT', paymentStatus: 'PROCESSING', amountMinor: 5500 }),
  sample('08', { providerName: 'Busan stay', status: 'CANCELLED_BY_PROVIDER', paymentStatus: 'REFUND_FAILED', currency: 'KRW', amountMinor: 90000 }),
  sample('09', { providerName: 'Kyoto stay', status: 'RECONCILING_DISPATCH', paymentStatus: 'CAPTURED' }),
];
export function fixtureService(scenario: Scenario, confirmed = () => false, asOf = new Date('2026-12-09T03:00:00Z')): BookingService {
  function snapshot(booking: Booking): Booking {
    return booking === stays[0]?.booking && confirmed()
      ? { ...booking, status: 'CONFIRMED', paymentStatus: 'CAPTURED' } : booking;
  }
  function assigned() {
    return stays.map(({ zone, booking }) => {
      const value = snapshot(booking);
      return { value, group: fixtureGroup(value, localDate(asOf, zone)) };
    });
  }
  function check(signal: AbortSignal) {
    signal.throwIfAborted();
    if (scenario === 'unauthorized' || scenario === 'unavailable') throw new BookingReadError(scenario);
  }
  return {
    async list({ group, cursor, signal }) {
      check(signal);
      if (scenario === 'empty') return { items: [], nextCursor: null };
      const rows = assigned().filter(row => row.group === group).map(row => row.value);
      // Two rows per fixture page exercise the real UI's opaque cursor handling.
      const pageSize = 2;
      const start = cursor === null ? 0 : Number(cursor.slice(group.length + 1));
      if (
        cursor !== null &&
        (!Number.isSafeInteger(start) ||
          start < pageSize ||
          start % pageSize !== 0 ||
          start >= rows.length ||
          cursor !== `${group}:${start}`)
      ) {
        throw new BookingReadError('invalid');
      }
      const end = start + pageSize;
      return {
        items: rows.slice(start, end),
        nextCursor: end < rows.length ? `${group}:${end}` : null,
      };
    },
    async detail(id, signal) {
      check(signal);
      const found = [...stays.map(row => row.booking), ...recent].find(row => row.bookingId === id);
      if (!found || scenario === 'empty') throw new BookingReadError('not-found');
      return snapshot(found);
    },
    async recent(signal) { check(signal); return scenario === 'empty' ? [] : [...recent, ...assigned().filter(row => row.group === null).map(row => row.value)]; },
  };
}
