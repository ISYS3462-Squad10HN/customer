import {
  bookingGroups,
  bookingStatuses,
  paymentStatuses,
} from '../model/booking.types';
import type {
  Booking,
  BookingPage,
  BookingPageRequest,
} from '../model/booking.types';

export type BookingReadErrorKind =
  'unauthorized' | 'not-found' | 'unavailable' | 'invalid';
export class BookingReadError extends Error {
  constructor(public readonly kind: BookingReadErrorKind) {
    super(kind);
  }
}

/** SCAFFOLD [Phong / mpe1903] implement shared authenticated GET transport. Paths include /api. */
export type AuthenticatedGet = (
  path: string,
  signal: AbortSignal,
) => Promise<Response>;
export type BookingService = {
  list: (request: BookingPageRequest) => Promise<BookingPage>;
  detail: (bookingId: string, signal: AbortSignal) => Promise<Booking>;
  // SCAFFOLD [Vinh / Vinhle1710] and [Nam / ncpz] agree owned recent-order discovery.
  // #166 proposes a separate session-owned Commerce read of durable unresolved attempts (#28/#96).
  // Until the browser contract is agreed, recent is fixture-only; grouped lists are not complete recovery.
  recent?: (signal: AbortSignal) => Promise<Booking[]>;
};

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
function record(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value))
    throw new BookingReadError('invalid');
  return value as Record<string, unknown>;
}
function id(value: unknown): value is string {
  return typeof value === 'string' && value.length === 36 && uuid.test(value);
}
function date(value: unknown): value is string {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value))
    return false;
  const time = Date.parse(value + 'T00:00:00Z');
  return (
    Number.isFinite(time) && new Date(time).toISOString().slice(0, 10) === value
  );
}
function integer(value: unknown, min: number): value is number {
  return (
    typeof value === 'number' && Number.isSafeInteger(value) && value >= min
  );
}
function optional(
  value: unknown,
  check: (value: unknown) => boolean,
  nullable = false,
): boolean {
  return value === undefined || (nullable && value === null) || check(value);
}
function text(value: unknown): value is string {
  return typeof value === 'string';
}
export function decodeBooking(value: unknown): Booking {
  const b = record(value);
  if (
    !id(b.bookingId) ||
    !id(b.providerId) ||
    !id(b.roomId) ||
    !date(b.checkInDate) ||
    !date(b.checkOutDate) ||
    !integer(b.roomQuantity, 1) ||
    !integer(b.adults, 1) ||
    !integer(b.children, 0) ||
    !bookingStatuses.some((s) => s === b.status) ||
    !paymentStatuses.some((s) => s === b.paymentStatus) ||
    typeof b.currency !== 'string' ||
    b.currency.length !== 3 ||
    !/^[A-Z]{3}$/.test(b.currency) ||
    !integer(b.amountMinor, 0) ||
    !optional(b.paymentId, id, true) ||
    !optional(b.providerBookingId, id, true) ||
    !optional(b.pmsBookingId, (v) => text(v) && v.length > 0, true) ||
    !optional(b.providerName, text) ||
    !optional(b.roomName, text) ||
    !optional(b.reviewEligibleFrom, date, true) ||
    !optional(b.reviewId, id, true) ||
    !optional(b.discountAmountMinor, (v) => integer(v, 0))
  )
    throw new BookingReadError('invalid');
  if (
    b.checkOutDate <= b.checkInDate ||
    (b.status === 'RECONCILING_PAYMENT' &&
      (b.paymentStatus !== 'PROCESSING' ||
        b.providerBookingId != null ||
        b.pmsBookingId != null)) ||
    (b.status === 'RECONCILING_DISPATCH' &&
      (b.paymentStatus !== 'CAPTURED' || b.providerBookingId != null)) ||
    ((b.status === 'AWAITING_PROVIDER' || b.status === 'CONFIRMED') &&
      (b.paymentStatus === 'PROCESSING' ||
        b.paymentStatus === 'REQUIRES_ACTION' ||
        b.paymentStatus === 'AUTHORIZED' ||
        b.paymentStatus === 'FAILED'))
  ) {
    throw new BookingReadError('invalid');
  }
  // Return the validated fields only; legacy USD values and unknown extensions are never used.
  return {
    bookingId: b.bookingId,
    paymentId: b.paymentId as Booking['paymentId'],
    providerId: b.providerId,
    roomId: b.roomId,
    checkInDate: b.checkInDate,
    checkOutDate: b.checkOutDate,
    roomQuantity: b.roomQuantity,
    adults: b.adults,
    children: b.children,
    currency: b.currency,
    amountMinor: b.amountMinor,
    status: b.status as Booking['status'],
    paymentStatus: b.paymentStatus as Booking['paymentStatus'],
    providerBookingId: b.providerBookingId as Booking['providerBookingId'],
    pmsBookingId: b.pmsBookingId as Booking['pmsBookingId'],
    providerName: b.providerName as Booking['providerName'],
    roomName: b.roomName as Booking['roomName'],
    reviewEligibleFrom: b.reviewEligibleFrom as Booking['reviewEligibleFrom'],
    reviewId: b.reviewId as Booking['reviewId'],
    discountAmountMinor:
      b.discountAmountMinor as Booking['discountAmountMinor'],
  };
}
async function read(
  get: AuthenticatedGet,
  path: string,
  signal: AbortSignal,
  forbidden: 'unauthorized' | 'not-found',
): Promise<unknown> {
  if (signal.aborted) throw new BookingReadError('unavailable');
  let response: Response;
  try {
    response = await get(path, signal);
  } catch {
    throw new BookingReadError('unavailable');
  }
  if (signal.aborted) throw new BookingReadError('unavailable');
  // An authenticated read must never accept a redirected login or resource response.
  if (response.redirected) throw new BookingReadError('invalid');
  if (response.status === 401) throw new BookingReadError('unauthorized');
  // A gateway may reject before Commerce maps an unowned order to 404.
  if (response.status === 403) throw new BookingReadError(forbidden);
  if (response.status === 404) throw new BookingReadError('not-found');
  if (response.status === 400) throw new BookingReadError('invalid');
  if (!response.ok) throw new BookingReadError('unavailable');
  if (response.status !== 200) throw new BookingReadError('invalid');
  const mediaType = response.headers
    .get('content-type')
    ?.split(';')[0]
    ?.trim()
    .toLowerCase();
  if (mediaType !== 'application/json') throw new BookingReadError('invalid');
  let value: unknown;
  try {
    value = await response.json();
  } catch {
    throw new BookingReadError(signal.aborted ? 'unavailable' : 'invalid');
  }
  if (signal.aborted) throw new BookingReadError('unavailable');
  return value;
}
export function createBookingService(get: AuthenticatedGet): BookingService {
  return {
    async list({ group, cursor, limit, signal }) {
      if (
        !bookingGroups.some((candidate) => candidate === group) ||
        !Number.isInteger(limit) ||
        limit < 1 ||
        limit > 50 ||
        (cursor !== null && (typeof cursor !== 'string' || cursor.length === 0))
      )
        throw new BookingReadError('invalid');
      const query = new URLSearchParams({ group, limit: String(limit) });
      if (cursor !== null) query.set('cursor', cursor);
      const page = record(
        await read(get, `/api/bookings?${query}`, signal, 'unauthorized'),
      );
      if (
        !Array.isArray(page.items) ||
        page.items.length > limit ||
        !(
          page.nextCursor === null ||
          (typeof page.nextCursor === 'string' && page.nextCursor.length > 0)
        )
      )
        throw new BookingReadError('invalid');
      const bookings: BookingPage = {
        items: [],
        nextCursor: page.nextCursor,
      };
      for (const item of page.items) {
        try {
          bookings.items.push(decodeBooking(item));
        } catch (error) {
          if (!(error instanceof BookingReadError) || error.kind !== 'invalid')
            throw error;
          bookings.partial = true;
        }
      }
      return bookings;
    },
    async detail(bookingId, signal) {
      if (!id(bookingId)) throw new BookingReadError('invalid');
      const requestedId = bookingId.toLowerCase();
      const booking = decodeBooking(
        await read(
          get,
          `/api/bookings/${encodeURIComponent(requestedId)}`,
          signal,
          'not-found',
        ),
      );
      if (booking.bookingId.toLowerCase() !== requestedId)
        throw new BookingReadError('invalid');
      return booking;
    },
  };
}
