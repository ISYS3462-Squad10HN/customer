import { amenities, categories, roomTypes } from './searchCriteria';

export type ProviderResult = {
  providerId: string;
  providerName: string;
  amenities?: (typeof amenities)[number][];
  offeredRoomTypes: (typeof roomTypes)[number][];
  city: string;
  country: string;
  cityCode: string;
  category: (typeof categories)[number];
  totalAvailableRooms: number;
  startingPricePerNight: number;
};

export type ProviderSearchOutcome =
  | { kind: 'results'; providers: ProviderResult[]; nextCursor: string | null }
  | { kind: 'invalid'; reason?: 'cursor' | 'location' }
  | { kind: 'unavailable' };

function isProvider(value: unknown): value is ProviderResult {
  if (typeof value !== 'object' || value === null) return false;
  const item = value as Partial<ProviderResult> & {
    stockBasis?: string;
    listedRoomCount?: unknown;
  };
  return (
    item.stockBasis === 'STAY_AVAILABILITY' &&
    !('listedRoomCount' in item) &&
    typeof item.providerId === 'string' &&
    item.providerId.length > 0 &&
    typeof item.providerName === 'string' &&
    typeof item.city === 'string' &&
    item.city.trim().length > 0 &&
    typeof item.country === 'string' &&
    /^[A-Z]{2}$/.test(item.country) &&
    typeof item.cityCode === 'string' &&
    /^[A-Z]{2}-[A-Z]{3}$/.test(item.cityCode) &&
    item.cityCode.startsWith(item.country + '-') &&
    (item.amenities === undefined ||
      (Array.isArray(item.amenities) &&
        item.amenities.every((value) => amenities.includes(value)))) &&
    Array.isArray(item.offeredRoomTypes) &&
    item.offeredRoomTypes.every((value) => roomTypes.includes(value)) &&
    categories.some((category) => category === item.category) &&
    typeof item.totalAvailableRooms === 'number' &&
    Number.isInteger(item.totalAvailableRooms) &&
    item.totalAvailableRooms >= 0 &&
    typeof item.startingPricePerNight === 'number' &&
    Number.isFinite(item.startingPricePerNight) &&
    item.startingPricePerNight >= 0
  );
}

async function invalidSearch(
  response: Response,
): Promise<ProviderSearchOutcome> {
  try {
    const body: unknown = await response.json();
    if (
      typeof body !== 'object' ||
      body === null ||
      !('code' in body) ||
      body.code !== 'VALIDATION_FAILED' ||
      !('details' in body) ||
      !Array.isArray(body.details)
    )
      return { kind: 'invalid' };
    const details = body.details.filter(
      (detail): detail is { field: string; issue: string } =>
        typeof detail === 'object' &&
        detail !== null &&
        typeof detail.field === 'string' &&
        typeof detail.issue === 'string',
    );
    // A cursor restart must not conceal a second, unrelated validation failure.
    if (
      details.length === body.details.length &&
      details.length > 0 &&
      details.every(
        (detail) =>
          detail.field === 'cursor' && detail.issue === 'ERR_INVALID_CURSOR',
      )
    )
      return { kind: 'invalid', reason: 'cursor' };
    if (
      details.some(
        (detail) =>
          detail.field === 'cityCode' &&
          detail.issue === 'ERR_INVALID_LOCATION',
      )
    )
      return { kind: 'invalid', reason: 'location' };
  } catch {
    // Unknown or malformed validation details require criteria correction.
  }
  return { kind: 'invalid' };
}

export async function fetchProviderSearch(
  query: string,
  signal: AbortSignal,
  cursor: string | null = null,
): Promise<ProviderSearchOutcome> {
  try {
    const params = new URLSearchParams(query);
    params.delete('cursor');
    if (cursor !== null) params.set('cursor', cursor);
    const response = await fetch(`/api/providers/search?${params}`, {
      signal,
      headers: { Accept: 'application/json' },
    });
    if (response.status === 400) return invalidSearch(response);
    if (!response.ok) return { kind: 'unavailable' };
    const body: unknown = await response.json();
    if (
      typeof body === 'object' &&
      body !== null &&
      'items' in body &&
      'hasMore' in body &&
      'nextCursor' in body &&
      typeof body.hasMore === 'boolean' &&
      (body.nextCursor === null ||
        (typeof body.nextCursor === 'string' && body.nextCursor.length > 0)) &&
      body.hasMore === (body.nextCursor !== null) &&
      Array.isArray(body.items) &&
      (!body.hasMore || body.items.length > 0) &&
      body.items.every(isProvider) &&
      body.items.every((item) =>
        (['city', 'country', 'cityCode'] as const).every(
          (key) => !params.has(key) || params.get(key) === item[key],
        ),
      )
    ) {
      return {
        kind: 'results',
        providers: body.items,
        nextCursor: body.nextCursor,
      };
    }
  } catch {
    // A transport or decoding failure is retryable, just like an unavailable source.
  }
  return { kind: 'unavailable' };
}

export function watchProviderSearch(
  query: string,
  onResponse: (outcome: ProviderSearchOutcome) => void,
  cursor: string | null = null,
) {
  const request = new AbortController();
  void fetchProviderSearch(query, request.signal, cursor).then((response) => {
    if (!request.signal.aborted) onResponse(response);
  });
  return () => request.abort();
}
