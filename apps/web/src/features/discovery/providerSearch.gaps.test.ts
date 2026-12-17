import { afterEach, expect, test, vi } from 'vitest';
import { fetchProviderSearch } from './providerSearch';

afterEach(() => vi.unstubAllGlobals());
const query = 'city=Tokyo&country=JP&cityCode=JP-TYO';
const provider = {
  providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
  providerName: 'Synthetic Tokyo hotel',
  category: 'HOTEL',
  city: 'Tokyo',
  country: 'JP',
  cityCode: 'JP-TYO',
  offeredRoomTypes: ['DOUBLE_BED'],
  amenities: [],
  stockBasis: 'STAY_AVAILABILITY',
  totalAvailableRooms: 4,
  startingPricePerNight: 58,
};
test.each(['city', 'country', 'cityCode', 'offeredRoomTypes'])(
  'C1 rejects a page missing required %s',
  async (field) => {
    const bad = { ...provider, [field]: undefined };
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        Response.json({
          items: [provider, bad],
          hasMore: false,
          nextCursor: null,
        }),
      ),
    );
    expect(
      await fetchProviderSearch(query, new AbortController().signal),
    ).toEqual({ kind: 'unavailable' });
  },
);
test('C1 rejects the entire cross-market page', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () =>
      Response.json({
        items: [
          provider,
          {
            ...provider,
            providerId: 'other',
            city: 'Seoul',
            country: 'KR',
            cityCode: 'KR-SEL',
          },
        ],
        hasMore: false,
        nextCursor: null,
      }),
    ),
  );
  expect(
    await fetchProviderSearch(query, new AbortController().signal),
  ).toEqual({ kind: 'unavailable' });
});
test.each([
  ['cursor', 'ERR_INVALID_CURSOR', 'cursor'],
  ['cityCode', 'ERR_INVALID_LOCATION', 'location'],
])(
  'C3 preserves %s/%s without exposing arbitrary error text',
  async (field, code, reason) => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        Response.json(
          {
            code: 'VALIDATION_FAILED',
            message: 'private diagnostic',
            traceId: 'private',
            details: [{ field, issue: code }],
          },
          { status: 400 },
        ),
      ),
    );
    expect(
      await fetchProviderSearch(query, new AbortController().signal, 'next'),
    ).toEqual({ kind: 'invalid', reason });
  },
);

test.each([
  null,
  { code: 'VALIDATION_FAILED' },
  {
    code: 'OTHER',
    details: [{ field: 'cursor', issue: 'ERR_INVALID_CURSOR' }],
  },
  { code: 'VALIDATION_FAILED', details: [null] },
  {
    code: 'VALIDATION_FAILED',
    details: [{ field: 'cursor', issue: 'UNKNOWN' }],
  },
  {
    code: 'VALIDATION_FAILED',
    details: [{ field: 'q', issue: 'ERR_INVALID_CURSOR' }],
  },
])(
  'C3 treats unknown validation details as criteria errors: %j',
  async (body) => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => Response.json(body, { status: 400 })),
    );
    expect(
      await fetchProviderSearch(query, new AbortController().signal, 'next'),
    ).toEqual({ kind: 'invalid' });
  },
);

test('C3 safely handles an unreadable validation body', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => new Response('<html>', { status: 400 })),
  );
  expect(
    await fetchProviderSearch(query, new AbortController().signal, 'next'),
  ).toEqual({ kind: 'invalid' });
});
