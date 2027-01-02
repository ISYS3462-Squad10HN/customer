import {
  paymentStatuses,
  type PaymentStatus,
} from '../trips/model/booking.types';
import type { RoomSelection } from '../discovery/roomList';
import { limited, waitMessage } from '../../shared/http';
import { portalSession } from '../sign-in/session';
import { portalKeeper, portalRequest } from '../sign-in/sessionKeeper';

export class CheckoutError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
  ) {
    super(message);
  }
}

export async function api<T>(
  path: string,
  signal: AbortSignal,
  body?: unknown,
  key?: string,
  reprice = false,
): Promise<T> {
  let response: Response;
  try {
    response = await portalRequest('/api/' + path, {
      signal,
      method: body === undefined ? 'GET' : 'POST',
      headers: {
        ...(body !== undefined && { 'Content-Type': 'application/json' }),
        ...(key && { 'Idempotency-Key': key }),
        ...(reprice && { 'X-Demo-Reprice': 'true' }),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch (error) {
    if (signal.aborted || (error as Error)?.name === 'AbortError') throw error;
    throw new Error('Connection interrupted. Check your connection and retry.');
  }
  // Recheck the session after a refused write. Only the customer can retry it.
  if (
    response.status === 401 &&
    body !== undefined &&
    portalSession.getSessionKey()
  ) {
    const result = await portalKeeper.refresh();
    signal.throwIfAborted();
    if (result !== 'ended')
      throw new CheckoutError(
        401,
        'UNAUTHORIZED',
        result === 'refreshed'
          ? 'Your session was renewed. Check the original attempt before trying again.'
          : typeof result === 'object'
            ? `We couldn’t check your session. ${waitMessage(result.retryAfter)}`
            : 'We couldn’t check your session. Check your connection and try again.',
      );
  }
  if (response.status === 401)
    throw new CheckoutError(
      401,
      'UNAUTHORIZED',
      'Your session ended. Sign in again.',
    );
  signal.throwIfAborted();
  const data = await response.json().catch(() => null);
  signal.throwIfAborted();
  if (!response.ok) {
    const code = typeof data?.code === 'string' ? data.code : '';
    const message =
      response.status === 429 && code === 'RATE_LIMITED'
        ? waitMessage(limited(response).retryAfter)
        : typeof data?.message === 'string'
          ? data.message
          : 'We couldn’t verify this request. Please try again.';
    throw new CheckoutError(response.status, code, message);
  }
  if (response.status !== 204 && (!data || typeof data !== 'object'))
    throw new Error('We couldn’t verify the response. Check again.');
  return data;
}

export type Quote = {
  quoteId: string;
  currency: 'USD' | 'KRW';
  amountMinor: number;
  discountAmountMinor: number;
  expiresAt: string;
};
export type Result = {
  bookingId: string;
  paymentId: string;
  status: string;
  paymentStatus: string;
};
export const isId = (value: unknown): value is string =>
  typeof value === 'string' &&
  /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i.test(value);

export async function recoverOrder(quoteId: string, signal: AbortSignal) {
  const result = await api<{ bookingId: string; paymentStatus: PaymentStatus }>(
    'bookings/recovery?quoteId=' + encodeURIComponent(quoteId),
    signal,
  );
  if (
    !isId(result.bookingId) ||
    !paymentStatuses.includes(result.paymentStatus)
  )
    throw new Error('We could not verify your original order yet.');
  return result;
}

export function stayRequest({ providerId, roomId, criteria }: RoomSelection) {
  const {
    cityCode,
    checkInDate,
    checkOutDate,
    adults,
    children,
    roomQuantity,
  } = criteria;
  return {
    providerId,
    roomId,
    cityCode,
    checkInDate,
    checkOutDate,
    roomQuantity,
    adults,
    children,
  };
}

export async function quoteStay(
  selection: RoomSelection,
  key: string,
  signal: AbortSignal,
  refreshOf?: string,
  reprice = false,
) {
  const quote = await api<Quote>(
    'booking-quotes',
    signal,
    { ...stayRequest(selection), refreshOf },
    key,
    reprice,
  );
  if (
    !isId(quote.quoteId) ||
    !['USD', 'KRW'].includes(quote.currency) ||
    ![quote.amountMinor, quote.discountAmountMinor].every(
      (x) => Number.isSafeInteger(x) && x >= 0,
    ) ||
    !Number.isFinite(Date.parse(quote.expiresAt))
  )
    throw new Error('The price could not be verified. Request another quote.');
  return quote;
}
