import { appendPage } from '../../../shared/headless/usePagedResults';
import type { Booking, BookingPage } from '../model/booking.types';
import { BookingReadError } from '../services/bookingService';

export function mergeBookingPage(
  previous: readonly Booking[],
  page: BookingPage,
  requested: string | null,
  seen: readonly string[],
) {
  return appendPage(
    previous,
    page,
    requested,
    seen,
    (booking) => booking.bookingId,
    () => new BookingReadError('invalid'),
  );
}
