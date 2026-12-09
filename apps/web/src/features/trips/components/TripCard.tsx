import type { Booking } from '../model/booking.types';
import { formatBookingMoney } from '../model/bookingMoney';
import { reviewStatus } from '../model/bookingStatus';
import { BookingStates } from './BookingStates';

export function TripCard({ booking, onOpen }: { booking: Booking; onOpen: (id: string) => void }) {
  return <li className="trips-card">
    <div><h3>{booking.providerName || 'Accommodation'}</h3><p>{booking.roomName || 'Room details pending'}</p>
      <p><time dateTime={booking.checkInDate}>{booking.checkInDate}</time> to <time dateTime={booking.checkOutDate}>{booking.checkOutDate}</time></p></div>
    <BookingStates booking={booking} />
    <div className="trips-total"><strong>{formatBookingMoney(booking.currency, booking.amountMinor)}</strong><p>{reviewStatus(booking)}</p>
      <button type="button" className="rs-button" aria-label={`View order ${booking.bookingId}`} onClick={() => onOpen(booking.bookingId)}>View order status</button></div>
  </li>;
}
