import type { Booking } from '../model/booking.types';
import { paymentLabels, reservationLabel } from '../model/bookingStatus';

export function BookingStates({
  booking,
  paymentLabel,
}: {
  booking: Booking;
  paymentLabel?: string;
}) {
  return (
    <dl className="trips-states">
      <div>
        <dt>Reservation</dt>
        <dd>{reservationLabel(booking)}</dd>
      </div>
      <div>
        <dt>Payment</dt>
        <dd aria-live={paymentLabel ? 'polite' : undefined}>
          {paymentLabel ?? paymentLabels[booking.paymentStatus]}
        </dd>
      </div>
    </dl>
  );
}
