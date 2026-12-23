import type { Booking } from '../model/booking.types';
import { paymentLabels, reservationLabel } from '../model/bookingStatus';

export function BookingStates({ booking }: { booking: Booking }) {
  return (
    <dl className="trips-states">
      <div>
        <dt>Reservation</dt>
        <dd>{reservationLabel(booking)}</dd>
      </div>
      <div>
        <dt>Payment</dt>
        <dd>{paymentLabels[booking.paymentStatus]}</dd>
      </div>
    </dl>
  );
}
