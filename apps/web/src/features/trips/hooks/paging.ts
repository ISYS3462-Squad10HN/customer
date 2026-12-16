import type { Booking, BookingPage } from '../model/booking.types';
import { BookingReadError } from '../services/bookingService';

/** Feature-specific merge until the shared usePagedResults interface is ready (#116). */
export function mergeBookingPage(
  previous: readonly Booking[],
  page: BookingPage,
  requested: string | null,
  seen: readonly string[],
) {
  if (
    page.nextCursor !== null &&
    (page.nextCursor === requested || seen.includes(page.nextCursor))
  ) {
    throw new BookingReadError('invalid');
  }
  const merged = new Map(
    previous.map((booking) => [booking.bookingId, booking]),
  );
  // Preserve the first snapshot when a later page repeats an order: the detail read is authoritative.
  for (const booking of page.items)
    if (!merged.has(booking.bookingId)) merged.set(booking.bookingId, booking);
  // A continuation that never adds a booking can trap the user in paging.
  // Fail visibly and allow a refresh; a terminal empty/duplicate page is valid.
  if (page.nextCursor !== null && merged.size === previous.length) {
    throw new BookingReadError('invalid');
  }
  return [...merged.values()];
}
