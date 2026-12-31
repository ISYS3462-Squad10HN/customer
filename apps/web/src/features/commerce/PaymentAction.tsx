import { followPortalLink } from '../../app/navigation';
import type { Booking } from '../trips/model/booking.types';

export function PaymentAction({ booking }: { booking: Booking | undefined }) {
  if (booking?.status !== 'RECONCILING_PAYMENT' || !booking.paymentId)
    return null;
  const href = '/checkout?reconcile=' + booking.bookingId;
  return (
    <a href={href} onClick={(event) => followPortalLink(event, href)}>
      Check payment in Checkout
    </a>
  );
}
