import type { Booking } from '../model/booking.types';
import { TripCard } from './TripCard';

export function TripList({ bookings, onOpen }: { bookings: readonly Booking[]; onOpen: (id: string) => void }) {
  return <ul className="trips-list">{bookings.map(booking => <TripCard key={booking.bookingId} booking={booking} onOpen={onOpen} />)}</ul>;
}
