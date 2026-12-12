import type { Booking } from '../model/booking.types';
import { bookingLabels, paymentLabels } from '../model/bookingStatus';

export function BookingStates({ booking }: { booking: Booking }) {
  return (
    <dl className="trips-states">
      <div>
        <dt>Reservation</dt>
        <dd>{bookingLabels[booking.status]}</dd>
      </div>
      <div>
        <dt>Payment</dt>
        <dd>{paymentLabels[booking.paymentStatus]}</dd>
      </div>
    </dl>
  );
}
