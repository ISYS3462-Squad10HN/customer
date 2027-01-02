import type { Booking } from '../model/booking.types';
import { formatBookingMoney } from '../model/bookingMoney';
import {
  paymentLabels,
  reservationLabel,
  reviewStatus,
} from '../model/bookingStatus';

import { useCountUp } from '../../../shared/headless/useCountUp';

/** Counts to the new amount when a refresh changes the total. */
function Total({ currency, amountMinor }: Booking) {
  const shown = useCountUp(amountMinor);
  return (
    <strong className="rs-digits">{formatBookingMoney(currency, shown)}</strong>
  );
}

/** One semantic table row; the same fields stack on narrow screens. */
export function TripCard({
  booking,
  onOpen,
  fullReference = false,
}: {
  booking: Booking;
  onOpen: (id: string) => void;
  fullReference?: boolean;
}) {
  const reference = fullReference
    ? booking.bookingId
    : booking.bookingId.slice(-8);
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
        {reservationLabel(booking)}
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
          <Total {...booking} />
          <p>Order {reference}</p>
          <p>{reviewStatus(booking)}</p>
          <button
            type="button"
            className="rs-button"
            data-trip-open={booking.bookingId}
            aria-label={`View order status ${reference}`}
            onClick={() => onOpen(booking.bookingId)}
          >
            View order status
          </button>
        </div>
      </td>
    </tr>
  );
}
