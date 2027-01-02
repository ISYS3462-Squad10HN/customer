import { countryCodes, toDialCode } from '../registration/countries';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import { isId } from './commerceService';
import type { PartnerStayRequest } from './StayFields';

/** Stays in another squad's room, booked through the PMS. The room's owner sets the price, collects
 * the payment and pays any refund, so this page only reports what the owner decided. */
export const partnerPath = 'demo/partner';
/** CP order IDs are UUIDs; the owner's opaque booking reference is not normalized. */
export const canonicalPmsOrderId = (value: unknown) =>
  isId(value) ? value.toLowerCase() : undefined;
export const partnerLink = (id: string) => '/trips?partner=' + id;
export const quoteLink = (from?: string) =>
  '/checkout?partner=hanoi' + (from ? '&from=' + from : '');

const statuses = [
  'QUOTE_PENDING',
  'QUOTE_UNANSWERED',
  'QUOTE_REFUSED',
  'QUOTED',
  'EXPIRED',
  'SUPERSEDED',
  'OUTCOME_UNKNOWN',
  'PENDING_APPROVAL',
  'CONFIRMED',
  'NOT_BOOKED',
  'CANCELLED',
] as const;
const paymentStatuses = [
  'UNPAID',
  'UNVERIFIED',
  'PAID',
  'REFUND_PENDING',
  'REFUNDED',
  'REFUND_FAILED',
] as const;

export type PmsOrder = {
  orderId: string;
  squadCode: string;
  stay: PartnerStayRequest;
  replacesOrderId: string | null;
  status: (typeof statuses)[number];
  failureCode: string | null;
  amountMinor: number | null;
  currency: string | null;
  cancellationPolicy: string | null;
  expiresAt: string | null;
  paymentStatus: (typeof paymentStatuses)[number];
  paymentOpened: boolean;
  pmsBookingId: string | null;
  bookingId: string | null;
  cancellation: 'REQUESTED' | 'REFUSED' | null;
  cancellationRefusal: string | null;
  denyReason: string | null;
  cancelledBy: 'CUSTOMER' | 'RECEPTIONIST' | null;
  cancellationReason: string | null;
  refundAmountMinor: number | null;
};

/** These can exist before the owner named a price. Every other order must show one. */
const unpriced = ['QUOTE_PENDING', 'QUOTE_UNANSWERED', 'QUOTE_REFUSED'];

const isAmount = (value: unknown) =>
  Number.isSafeInteger(value) && Number(value) > 0;
const isTime = (value: unknown) =>
  typeof value === 'string' && Number.isFinite(Date.parse(value));

function hasStay({ stay }: PmsOrder) {
  return (
    stay !== null &&
    typeof stay === 'object' &&
    isTime(stay.checkInDate) &&
    isTime(stay.checkOutDate) &&
    stay.checkInDate < stay.checkOutDate &&
    [stay.adults, stay.children, stay.roomQuantity].every(Number.isSafeInteger)
  );
}

function hasPrice(order: PmsOrder) {
  return (
    isAmount(order.amountMinor) &&
    /^[A-Z]{3}$/.test(order.currency ?? '') &&
    isTime(order.expiresAt) &&
    Boolean(order.cancellationPolicy?.trim())
  );
}

/** Accepts an order only when everything the customer decides on is present and possible. */
export function readOrder(order: PmsOrder, id: string): PmsOrder {
  const canonicalId = canonicalPmsOrderId(id);
  // A request nobody answered can expire, or be replaced, without a price.
  const needsPrice =
    !unpriced.includes(order?.status) &&
    !(
      ['EXPIRED', 'SUPERSEDED'].includes(order?.status) &&
      order.amountMinor === null
    );
  if (
    !canonicalId ||
    canonicalPmsOrderId(order?.orderId) !== canonicalId ||
    !statuses.includes(order.status) ||
    !paymentStatuses.includes(order.paymentStatus) ||
    typeof order.paymentOpened !== 'boolean' ||
    !hasStay(order) ||
    (needsPrice && !hasPrice(order)) ||
    (order.refundAmountMinor !== null && !isAmount(order.refundAmountMinor))
  )
    throw new Error(
      'This stay could not be verified. Try again before paying or booking elsewhere.',
    );
  return order.orderId === canonicalId
    ? order
    : { ...order, orderId: canonicalId };
}

/** The owners' payment pages. Anything else could be an attempt to collect a card. */
const paymentHosts = [
  'checkout.stripe.com',
  'www.paypal.com',
  'www.sandbox.paypal.com',
];

export function readPaymentUrl(value: unknown) {
  const url = toUrl(value);
  if (
    url?.protocol !== 'https:' ||
    !paymentHosts.includes(url.host) ||
    url.username ||
    url.password
  )
    throw new Error(
      'The hotel’s payment page could not be verified. You haven’t been charged here.',
    );
  return url.href;
}

function toUrl(value: unknown) {
  try {
    return new URL(String(value));
  } catch {
    return undefined;
  }
}

/** Refunds arrive in steps, so REFUNDED alone can still mean a part of the payment. */
const isFullyRefunded = (order: PmsOrder) =>
  order.paymentStatus === 'REFUNDED' &&
  order.refundAmountMinor !== null &&
  order.refundAmountMinor === order.amountMinor;

/** How long to wait before reading the order again, or undefined when nothing is expected. */
export function pollDelay(order: PmsOrder) {
  if (order.status === 'QUOTE_PENDING') return 2_000;
  const isChanging =
    ['QUOTED', 'OUTCOME_UNKNOWN', 'PENDING_APPROVAL'].includes(order.status) ||
    ['UNVERIFIED', 'REFUND_PENDING', 'REFUND_FAILED'].includes(
      order.paymentStatus,
    ) ||
    (order.paymentStatus === 'PAID' &&
      ['EXPIRED', 'SUPERSEDED', 'NOT_BOOKED', 'CANCELLED'].includes(
        order.status,
      )) ||
    (order.paymentStatus === 'REFUNDED' && !isFullyRefunded(order)) ||
    order.cancellation === 'REQUESTED';
  if (isChanging) return 10_000;
  // The hotel can still report that a complete refund failed later, for example at the bank.
  return isFullyRefunded(order) ? 60_000 : undefined;
}

/**
 * A price whose payment page was opened may already be paid. Replacing it would give up that
 * booking, so a new price waits until the owner has checked. After expiry only a full refund
 * settles it.
 */
export function canAskNewPrice(order: PmsOrder) {
  return (
    ['QUOTE_UNANSWERED', 'QUOTE_REFUSED', 'NOT_BOOKED'].includes(
      order.status,
    ) ||
    (order.status === 'QUOTED' && !order.paymentOpened) ||
    (order.status === 'EXPIRED' &&
      (!order.paymentOpened || isFullyRefunded(order)))
  );
}

/** The earlier order a new request closes. Commerce can only close one that got a price. */
export function replacedBy(order: PmsOrder) {
  if (order.status === 'QUOTED' || order.status === 'EXPIRED')
    return order.orderId;
  if (
    order.status === 'QUOTE_REFUSED' &&
    order.failureCode !== 'PREVIOUS_ORDER_PAID'
  )
    return order.replacesOrderId ?? undefined;
  return undefined;
}

/** Once the payment page was opened, the customer may have paid and can still change their mind. */
export const canCancel = (order: PmsOrder) =>
  (['OUTCOME_UNKNOWN', 'PENDING_APPROVAL', 'CONFIRMED'].includes(
    order.status,
  ) ||
    (['QUOTED', 'EXPIRED'].includes(order.status) && order.paymentOpened)) &&
  order.cancellation === null;

// --- what the customer reads ---

/** Follows an error shown to someone who just came back from the payment page. */
export const returnWarning =
  ' Don’t pay again. If you paid the hotel, we still have to check with them.';

const titles: Record<PmsOrder['status'], string> = {
  QUOTE_PENDING: 'Asking the hotel for a price',
  QUOTE_UNANSWERED: 'The hotel hasn’t answered',
  QUOTE_REFUSED: 'No price for this stay',
  QUOTED: 'Review your price',
  EXPIRED: 'This price expired',
  SUPERSEDED: 'Replaced by a newer price',
  OUTCOME_UNKNOWN: 'Checking your payment',
  PENDING_APPROVAL: 'Waiting for the hotel to confirm',
  CONFIRMED: 'Booking confirmed',
  NOT_BOOKED: 'Not booked',
  CANCELLED: 'Stay cancelled',
};

export function title(order: PmsOrder, isExpired = false) {
  return titles[isExpired ? 'EXPIRED' : order.status];
}

const refusals: Record<string, string> = {
  NOT_ENOUGH_ROOMS:
    'There are not enough free rooms for these dates. Try other dates or fewer rooms.',
  ROOM_NOT_FOUND: 'The hotel no longer offers this room.',
  INVALID_DATE_RANGE: 'The hotel doesn’t accept these dates. Try other dates.',
  INVALID_QUANTITY: 'The hotel doesn’t accept this number of rooms.',
  PREVIOUS_ORDER_PAID:
    'Your earlier price was already paid, so the hotel refunds that payment in full. Ask for a new price to book.',
};
const bookingFailures: Record<string, string> = {
  NOT_ENOUGH_ROOMS: 'The last room went before your booking arrived.',
  PAYMENT_NOT_COMPLETED:
    'The hotel didn’t receive a payment, so nothing was booked.',
  QUOTE_EXPIRED: 'The payment came after the price expired.',
  CANCELLED: 'You cancelled before the hotel booked this stay.',
};
const cancellationRefusals: Record<string, string> = {
  PAST_CHECKIN: 'The hotel won’t cancel because the check-in date has passed.',
};

export function explanation(order: PmsOrder, isExpired = false) {
  if (isExpired)
    return order.paymentOpened
      ? 'If you paid, we’re checking with the hotel. Don’t pay again.'
      : 'Ask for a new price to book this stay.';
  switch (order.status) {
    case 'QUOTE_PENDING':
      return 'This page updates by itself. You can also find this stay in Partner stays later.';
    case 'QUOTE_UNANSWERED':
      return 'Nothing is booked. Ask again, or try other dates.';
    case 'QUOTE_REFUSED':
      return (
        refusals[order.failureCode ?? ''] ??
        'The hotel can’t offer this stay. Try other dates.'
      );
    case 'QUOTED':
      return order.paymentOpened
        ? 'You opened the hotel’s payment page. Finish paying there, or tell us once you’ve paid.'
        : 'You pay the hotel on its own payment page, then come back here.';
    case 'EXPIRED':
      return order.paymentOpened && order.paymentStatus === 'UNVERIFIED'
        ? 'The price expired. If you paid, we’re checking with the hotel. Don’t pay again.'
        : order.paymentOpened
          ? 'The price expired. Check the payment status below.'
          : 'Nothing is booked.';
    case 'SUPERSEDED':
      return order.paymentOpened && order.paymentStatus === 'UNVERIFIED'
        ? 'A newer price replaced this one. If you paid, check the payment status here before paying again.'
        : 'You asked for another price. Use the newer one in Partner stays.';
    case 'OUTCOME_UNKNOWN':
      return 'The hotel is checking your payment and your room. Your stay isn’t confirmed yet. Don’t pay again.';
    case 'PENDING_APPROVAL':
      return 'The hotel has your booking and still has to approve it.';
    case 'CONFIRMED':
      return 'The hotel is expecting you.';
    case 'NOT_BOOKED':
      return (
        bookingFailures[order.failureCode ?? ''] ??
        'The hotel couldn’t book this stay.'
      );
    case 'CANCELLED':
      return cancelledText(order);
  }
}

function cancelledText({ cancelledBy, cancellationReason }: PmsOrder) {
  if (cancelledBy !== 'RECEPTIONIST') return 'You cancelled this stay.';
  return cancellationReason
    ? `The hotel cancelled this stay: ${cancellationReason}`
    : 'The hotel cancelled this stay.';
}

/** Where the customer's money is, or undefined when no payment was possible. */
export function paymentText(order: PmsOrder) {
  const refund =
    order.refundAmountMinor && order.currency
      ? ` ${formatBookingMoney(order.currency, order.refundAmountMinor)}`
      : '';
  switch (order.paymentStatus) {
    case 'UNPAID':
      return undefined;
    case 'UNVERIFIED':
      if (order.status === 'CANCELLED')
        return 'The hotel is checking whether you paid and whether a refund is due under its policy. Don’t pay again.';
      return ['EXPIRED', 'SUPERSEDED', 'NOT_BOOKED'].includes(order.status)
        ? 'If you paid, the hotel refunds it in full. We’re checking with the hotel. Don’t pay again.'
        : 'Payment not verified yet.';
    case 'PAID':
      if (
        ['EXPIRED', 'SUPERSEDED', 'NOT_BOOKED', 'CANCELLED'].includes(
          order.status,
        )
      )
        return 'Paid to the hotel. We’re waiting for the hotel’s refund update. Contact the hotel if you need help.';
      return 'Paid to the hotel.';
    case 'REFUND_PENDING':
      return `The hotel is refunding${refund || ' your payment'}.`;
    case 'REFUNDED':
      return `The hotel refunded${refund || ' your payment'}.`;
    case 'REFUND_FAILED':
      return `The hotel couldn’t send your refund${refund && ' of' + refund}. Contact the hotel to receive it.`;
  }
}

export function cancellationText(order: PmsOrder) {
  if (order.status === 'CANCELLED') return undefined;
  if (order.cancellation === 'REQUESTED')
    return 'You asked to cancel. Waiting for the hotel to answer. Your stay isn’t cancelled yet.';
  if (order.cancellation === 'REFUSED')
    return (
      cancellationRefusals[order.denyReason ?? ''] ??
      'The hotel refused to cancel this stay under its policy.'
    );
  if (canCancel(order) && order.cancellationRefusal === 'BOOKING_NOT_FOUND')
    return 'The hotel hadn’t received your booking yet, so it wasn’t cancelled. You can ask again.';
  return undefined;
}

// --- the guest ---

export type Guest = {
  fullName: string;
  email: string;
  phone: string;
  countryCode: string;
};
export const guestFields = [
  'fullName',
  'email',
  'phone.dialCode',
  'phone.number',
  'countryCode',
] as const;
export type GuestField = (typeof guestFields)[number];
/** The fields as typed, so a later request can fill them in again. */
export type GuestInput = Record<GuestField, string>;
export type GuestErrors = Partial<Record<GuestField, string>>;

export function readGuest(data: FormData): GuestInput {
  const read = (name: GuestField) => String(data.get(name) ?? '').trim();
  return {
    fullName: read('fullName'),
    email: read('email'),
    'phone.dialCode': read('phone.dialCode'),
    'phone.number': read('phone.number'),
    countryCode: read('countryCode'),
  };
}

export function toGuest(input: GuestInput): Guest {
  return {
    fullName: input.fullName,
    email: input.email,
    phone:
      toDialCode(input['phone.dialCode']) +
      input['phone.number'].replace(/[\s().-]/g, ''),
    countryCode: input.countryCode,
  };
}

/** Early feedback. Commerce repeats every check. */
export function guestErrors(input: GuestInput): GuestErrors {
  const errors: GuestErrors = {};
  const { phone } = toGuest(input);
  if (!input.fullName || input.fullName.length > 120)
    errors.fullName = 'Enter the guest’s full name, up to 120 characters.';
  if (
    input.email.length > 254 ||
    !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(input.email)
  )
    errors.email = 'Enter an email like name@example.com.';
  if (!/^\+[1-9]\d{0,3}$/.test(toDialCode(input['phone.dialCode'])))
    errors['phone.dialCode'] = 'Choose or enter the phone’s country code.';
  else if (!/^\+[1-9]\d{6,14}$/.test(phone))
    errors['phone.number'] =
      'Enter the phone number in digits, without the country code.';
  if (!input['phone.number'])
    errors['phone.number'] = 'Enter the guest’s phone number.';
  if (!countryCodes.includes(input.countryCode))
    errors.countryCode = 'Select a country.';
  return errors;
}
