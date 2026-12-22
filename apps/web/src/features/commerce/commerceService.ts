import type { RoomSelection } from '../discovery/roomList';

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
    response = await fetch('/api/' + path, {
      method: body === undefined ? 'GET' : 'POST',
      redirect: 'error',
      credentials: 'same-origin',
      cache: 'no-store',
      signal,
      headers: {
        Accept: 'application/json',
        ...(body !== undefined && { 'Content-Type': 'application/json' }),
        ...(key && { 'Idempotency-Key': key }),
        ...(reprice && { 'X-Demo-Reprice': 'true' }),
      },
      body: JSON.stringify(body),
    });
  } catch {
    throw new Error('Connection interrupted. Check your connection and retry.');
  }
  signal.throwIfAborted();
  const data = await response.json().catch(() => null);
  signal.throwIfAborted();
  if (!response.ok)
    throw new CheckoutError(
      response.status,
      data?.code,
      typeof data?.message === 'string'
        ? data.message
        : 'We couldn’t verify this request. Please try again.',
    );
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
