import type { Booking } from '../model/booking.types';
import { TripCard } from './TripCard';

export function TripList({
  bookings,
  onOpen,
  busy = false,
}: {
  bookings: readonly Booking[];
  onOpen: (id: string) => void;
  /** A read is replacing these rows. */
  busy?: boolean;
}) {
  const suffixes = new Set<string>();
  const collisions = new Set<string>();
  for (const { bookingId } of bookings) {
    const suffix = bookingId.slice(-8).toLowerCase();
    if (suffixes.has(suffix)) collisions.add(suffix);
    suffixes.add(suffix);
  }
  return (
    <table
      className="trips-list"
      role="table"
      aria-label="Bookings and order status"
      aria-busy={busy || undefined}
    >
      <thead role="rowgroup">
        <tr role="row">
          <th scope="col" role="columnheader">
            Stay
          </th>
          <th scope="col" role="columnheader">
            Reservation
          </th>
          <th scope="col" role="columnheader">
            Payment
          </th>
          <th scope="col" role="columnheader">
            Total and details
          </th>
        </tr>
      </thead>
      <tbody role="rowgroup">
        {bookings.map((booking) => (
          <TripCard
            key={booking.bookingId}
            booking={booking}
            onOpen={onOpen}
            fullReference={collisions.has(
              booking.bookingId.slice(-8).toLowerCase(),
            )}
          />
        ))}
      </tbody>
    </table>
  );
}
