import type { Booking } from '../model/booking.types';
import { formatBookingMoney } from '../model/bookingMoney';
import {
  bookingLabels,
  paymentLabels,
  reviewStatus,
} from '../model/bookingStatus';

/** One semantic table row; the same fields stack on narrow screens. */
export function TripCard({
  booking,
  onOpen,
}: {
  booking: Booking;
  onOpen: (id: string) => void;
}) {
  return (
    <tr className="trips-card" role="row">
      <td role="cell">
        <h3>{booking.providerName || 'Accommodation'}</h3>
        <p>{booking.roomName || 'Room details pending'}</p>
        <p>
          <time dateTime={booking.checkInDate}>{booking.checkInDate}</time> to{' '}
          <time dateTime={booking.checkOutDate}>{booking.checkOutDate}</time>
        </p>
      </td>
      <td role="cell">
        <span className="trips-mobile-label" aria-hidden="true">
          Reservation
        </span>
        {bookingLabels[booking.status]}
      </td>
      <td role="cell">
        <span className="trips-mobile-label" aria-hidden="true">
          Payment
        </span>
        {paymentLabels[booking.paymentStatus]}
      </td>
      <td role="cell">
        <div className="trips-total">
          <span className="trips-mobile-label" aria-hidden="true">
            Total
          </span>
          <strong>
            {formatBookingMoney(booking.currency, booking.amountMinor)}
          </strong>
          <p>{reviewStatus(booking)}</p>
          <button
            type="button"
            className="rs-button"
            data-trip-open={booking.bookingId}
            aria-label={`View order status ${booking.bookingId.slice(-8)}`}
            onClick={() => onOpen(booking.bookingId)}
          >
            View order status
          </button>
        </div>
      </td>
    </tr>
  );
}
