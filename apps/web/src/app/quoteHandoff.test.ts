import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { afterSignIn, signInHref } from './routes';
import { quoteStay } from '../features/commerce/commerceService';
import { portalSession } from '../features/sign-in/session';
import {
  checkoutSelection,
  parseRoomDetailHref,
  roomCheckoutHref,
  roomDetailHref,
} from '../features/discovery/roomList';

// API 77f6065, local-search-id-proposal.md. Synthetic owner IDs only.
const seeded = {
  providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
  branchId: '01a1f640-bc00-7b4d-8541-4c11297f4950',
  roomId: '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9',
};
const existing = {
  providerId: '874a8610-1a16-4afa-b5de-bf3b11ef2131',
  branchId: '58a50d44-fb1c-492c-98d2-714f8539be88',
  roomId: '8225978a-2679-49a1-bac2-9a09de0311a1',
};
const stay = {
  cityCode: 'JP-TYO',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-15',
  adults: 2,
  children: 1,
  roomQuantity: 2,
};

beforeEach(() =>
  portalSession.signIn({
    accessToken: 'synthetic-token',
    expiresInSeconds: 900,
    customerId: '019af234-5100-7000-8d00-000000000001',
    role: 'CUSTOMER',
  }),
);
afterEach(() => {
  portalSession.signOut();
  vi.unstubAllGlobals();
});

test.each([
  seeded,
  existing,
  { ...existing, providerId: existing.providerId.toUpperCase() },
])(
  'the first quote preserves $providerId through sign-in without sending branchId',
  async ({ providerId, branchId, roomId }) => {
    const detail = parseRoomDetailHref(
      roomDetailHref(providerId, roomId, stay, branchId)!,
    )!;
    const target = afterSignIn(signInHref(roomCheckoutHref(detail)!), {
      status: 'signed-in',
      admin: false,
      premium: false,
    });
    const selection = checkoutSelection(target)!;
    expect(selection.branchId).toBe(branchId);
    const send = vi.fn<typeof fetch>().mockResolvedValue(
      Response.json({
        quoteId: '019af234-5100-7000-8d00-000000000002',
        currency: 'USD',
        amountMinor: 11475,
        discountAmountMinor: 2025,
        expiresAt: '2027-01-01T10:15:00Z',
      }),
    );
    vi.stubGlobal('fetch', send);
    const key = 'first-quote-0001';
    await quoteStay(selection, key, new AbortController().signal);
    expect(send).toHaveBeenCalledTimes(1);
    const [url, request] = send.mock.calls[0]!;
    expect(url).toBe('/api/booking-quotes');
    expect(request?.method).toBe('POST');
    expect(new Headers(request?.headers).get('Idempotency-Key')).toBe(key);
    expect(JSON.parse(String(request?.body))).toEqual({
      providerId,
      roomId,
      ...stay,
    });
  },
);

test.each(['providerId', 'roomId', 'branchId'] as const)(
  'a prefixed %s cannot be converted into a quote selection',
  (field) => {
    const href = roomCheckoutHref(
      parseRoomDetailHref(
        roomDetailHref(
          seeded.providerId,
          seeded.roomId,
          stay,
          seeded.branchId,
        )!,
      )!,
    )!;
    expect(
      checkoutSelection(href.replace(seeded[field], 'legacy-' + seeded[field])),
    ).toBeUndefined();
  },
);
