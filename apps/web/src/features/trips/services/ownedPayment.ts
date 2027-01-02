import type { ApiRequest } from '../../../shared/http';
import {
  paymentStatuses,
  type Booking,
  type PaymentStatus,
} from '../model/booking.types';

/** A booking snapshot and its payment can advance independently after cancellation. */
export async function readOwnedPayment(
  request: ApiRequest,
  booking: Booking,
  signal: AbortSignal,
): Promise<PaymentStatus> {
  const id = booking.paymentId;
  if (!id) throw new Error('Missing payment');
  const response = await request('/api/payments/' + encodeURIComponent(id), {
    method: 'GET',
    signal,
    cache: 'no-store',
  });
  if (
    response.redirected ||
    response.status !== 200 ||
    response.headers
      .get('Content-Type')
      ?.split(';')[0]
      ?.trim()
      .toLowerCase() !== 'application/json'
  )
    throw new Error('Payment unavailable');
  const payment = await response.json();
  signal.throwIfAborted();
  if (
    payment?.purpose !== 'BOOKING' ||
    typeof payment.paymentId !== 'string' ||
    payment.paymentId.toLowerCase() !== id.toLowerCase() ||
    typeof payment.bookingId !== 'string' ||
    payment.bookingId.toLowerCase() !== booking.bookingId.toLowerCase() ||
    payment.currency !== booking.currency ||
    payment.amountMinor !== booking.amountMinor ||
    !paymentStatuses.includes(payment.status) ||
    (payment.refundedAmountMinor !== undefined &&
      (!Number.isSafeInteger(payment.refundedAmountMinor) ||
        payment.refundedAmountMinor < 0 ||
        payment.refundedAmountMinor > booking.amountMinor))
  )
    throw new Error('Payment does not match booking');
  return payment.status;
}
