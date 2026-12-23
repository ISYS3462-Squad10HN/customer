import type {
  Booking,
  BookingGroup,
  BookingStatus,
  PaymentStatus,
} from './booking.types';

export const groupLabels: Record<BookingGroup, string> = {
  PENDING_AND_ACTIVE: 'Pending and active',
  NOT_REVIEWED: 'Not reviewed',
  PAST: 'Past',
};
export const bookingLabels: Record<BookingStatus, string> = {
  RECONCILING_PAYMENT: 'Checking payment outcome',
  RECONCILING_DISPATCH: 'Checking reservation delivery',
  AWAITING_PROVIDER: 'Awaiting provider acknowledgement',
  PENDING_APPROVAL: 'Awaiting provider approval',
  CONFIRMED: 'Confirmed',
  CANCELLATION_REQUESTED: 'Cancellation requested',
  CANCELLED_BY_CUSTOMER: 'Cancelled by customer',
  CANCELLED_BY_PROVIDER: 'Cancelled by provider',
  REJECTED: 'Rejected by provider',
};
export const paymentLabels: Record<PaymentStatus, string> = {
  PROCESSING: 'Processing',
  REQUIRES_ACTION: 'Action required',
  AUTHORIZED: 'Authorized',
  CAPTURED: 'Captured',
  RELEASED: 'Released to provider',
  PAID_OUT: 'Paid out to provider',
  REFUND_PENDING: 'Refund pending',
  REFUNDED: 'Refunded',
  REFUND_FAILED: 'Refund failed',
  FAILED: 'Payment failed',
};

/** A provider rejection always leads to a refund, so a failed payment means the order never reached the provider. */
export function reservationLabel({ status, paymentStatus }: Booking): string {
  return status === 'REJECTED' && paymentStatus === 'FAILED'
    ? 'Booking not submitted'
    : bookingLabels[status];
}

export function reviewStatus(booking: Booking): string {
  if (booking.reviewId) return 'Review recorded';
  if (booking.status === 'CONFIRMED' && booking.reviewEligibleFrom) {
    return `First review date: ${booking.reviewEligibleFrom}. Eligibility must be checked by Reviews.`;
  }
  return 'Review availability not established';
}
