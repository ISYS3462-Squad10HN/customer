import type { ApiRequest } from '../../../shared/http';
import { limited, waitMessage } from '../../../shared/http';
import type { Booking } from '../model/booking.types';

const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
const cancellable = new Set<Booking['status']>([
  'RECONCILING_DISPATCH',
  'AWAITING_PROVIDER',
  'PENDING_APPROVAL',
  'CONFIRMED',
]);
const captured = new Set<Booking['paymentStatus']>([
  'CAPTURED',
  'RELEASED',
  'PAID_OUT',
]);

export function canRequestCancellation(booking: Booking) {
  return cancellable.has(booking.status) && captured.has(booking.paymentStatus);
}

export type CancellationIntent =
  { key: string; state: 'unconfirmed' } | { state: 'submitted' };

export function cancellationKey(customerId: string, bookingId: string) {
  return (
    'roomscanner:trips:cancel:' +
    customerId.toLowerCase() +
    ':' +
    bookingId.toLowerCase()
  );
}

export function readCancellation(
  key: string,
): CancellationIntent | null | 'unavailable' {
  try {
    const saved = sessionStorage.getItem(key);
    if (saved === null) return null;
    const value: { key?: unknown; state?: unknown } | null = JSON.parse(saved);
    if (value?.state === 'submitted') return { state: 'submitted' };
    if (
      value?.state === 'unconfirmed' &&
      typeof value.key === 'string' &&
      uuid.test(value.key)
    )
      return { key: value.key, state: 'unconfirmed' };
  } catch {
    // A blocked or damaged store cannot guarantee an unchanged retry.
  }
  return 'unavailable';
}

export function saveCancellation(
  key: string,
  value: CancellationIntent,
): boolean {
  try {
    sessionStorage.setItem(key, JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
}

const unknown =
  'The cancellation response could not be verified. Check the order status before retrying.';

export async function postCancellation(
  request: ApiRequest,
  id: string,
  key: string,
  signal: AbortSignal,
) {
  if (!uuid.test(id) || !uuid.test(key)) return unknown;
  const bookingId = id.toLowerCase();
  try {
    const response = await request(
      '/api/bookings/' + bookingId + '/cancellation-requests',
      {
        method: 'POST',
        signal,
        cache: 'no-store',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
        body: '{}',
      },
    );
    signal.throwIfAborted();
    if (response.status === 401)
      return 'Your session changed. Check your booking again.';
    if (response.status === 403 || response.status === 404)
      return 'This booking is not available.';
    if (response.status === 409)
      return 'The request conflicts with the current booking. Check its latest status.';
    if (response.status === 429)
      return waitMessage(limited(response).retryAfter);
    if (
      response.redirected ||
      response.status !== 202 ||
      response.headers
        .get('Content-Type')
        ?.split(';')[0]
        ?.trim()
        .toLowerCase() !== 'application/json'
    )
      return unknown;
    const ack: unknown = await response.json();
    signal.throwIfAborted();
    if (
      !ack ||
      typeof ack !== 'object' ||
      !('bookingId' in ack) ||
      typeof ack.bookingId !== 'string' ||
      ack.bookingId.toLowerCase() !== bookingId ||
      !('status' in ack) ||
      ack.status !== 'CANCELLATION_REQUESTED'
    )
      return unknown;
    return 'submitted';
  } catch {
    return unknown;
  }
}
