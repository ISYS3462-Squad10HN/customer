export const bookingGroups = [
  'PENDING_AND_ACTIVE',
  'NOT_REVIEWED',
  'PAST',
] as const;
export type BookingGroup = (typeof bookingGroups)[number];

export const bookingStatuses = [
  'RECONCILING_PAYMENT',
  'RECONCILING_DISPATCH',
  'AWAITING_PROVIDER',
  'PENDING_APPROVAL',
  'CONFIRMED',
  'CANCELLATION_REQUESTED',
  'CANCELLED_BY_CUSTOMER',
  'CANCELLED_BY_PROVIDER',
  'REJECTED',
] as const;
export type BookingStatus = (typeof bookingStatuses)[number];
export const paymentStatuses = [
  'PROCESSING',
  'REQUIRES_ACTION',
  'AUTHORIZED',
  'CAPTURED',
  'RELEASED',
  'PAID_OUT',
  'REFUND_PENDING',
  'REFUNDED',
  'REFUND_FAILED',
  'FAILED',
] as const;
export type PaymentStatus = (typeof paymentStatuses)[number];

/** Pinned OpenAPI 2.0.0-draft.1; bookingId identifies the CP order. */
export type Booking = {
  bookingId: string;
  paymentId?: string | null;
  providerBookingId?: string | null;
  pmsBookingId?: string | null;
  providerId: string;
  providerName?: string;
  roomId: string;
  roomName?: string;
  checkInDate: string;
  checkOutDate: string;
  roomQuantity: number;
  adults: number;
  children: number;
  status: BookingStatus;
  paymentStatus: PaymentStatus;
  currency: string;
  amountMinor: number;
  discountAmountMinor?: number;
  reviewEligibleFrom?: string | null;
  reviewId?: string | null;
};
export type BookingPage = {
  items: Booking[];
  nextCursor: string | null;
  partial?: true;
};
export type BookingPageRequest = {
  group: BookingGroup;
  cursor: string | null;
  limit: number;
  signal: AbortSignal;
};
