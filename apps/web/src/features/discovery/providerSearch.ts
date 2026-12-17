import { amenities, categories, roomTypes } from './searchCriteria';
import { isPpId } from './roomList';

export type ProviderResult = {
  providerId: string;
  providerName: string;
  amenities?: (typeof amenities)[number][];
  offeredRoomTypes: (typeof roomTypes)[number][];
  city: string;
  country: string;
  cityCode: string;
  category: (typeof categories)[number];
  startingPricePerNight: number;
  sourceSquadId?: string | null;
} & (
  | { stockBasis: 'STAY_AVAILABILITY'; totalAvailableRooms: number }
  | { stockBasis: 'CATALOGUE'; listedRoomCount: number }
);

export type ProviderSearchOutcome =
  | { kind: 'results'; providers: ProviderResult[]; nextCursor: string | null }
  | {
      kind: 'invalid';
      details?: { field: string; issue: string }[];
      traceId?: string;
    }
  | { kind: 'unavailable' };

type SearchValidationDetail = { field: string; issue: string };

function isRoomCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function isProvider(value: unknown): value is ProviderResult {
  if (typeof value !== 'object' || value === null) return false;
  const item = value as Partial<ProviderResult> & {
    totalAvailableRooms?: unknown;
    listedRoomCount?: unknown;
  };
  const validStock =
    item.stockBasis === 'STAY_AVAILABILITY'
      ? isRoomCount(item.totalAvailableRooms) && !('listedRoomCount' in item)
      : item.stockBasis === 'CATALOGUE' &&
        isRoomCount(item.listedRoomCount) &&
        !('totalAvailableRooms' in item);
  return (
    validStock &&
    (item.sourceSquadId === undefined ||
      item.sourceSquadId === null ||
      typeof item.sourceSquadId === 'string') &&
    isPpId(item.providerId) &&
    typeof item.providerName === 'string' &&
    typeof item.city === 'string' &&
    item.city.trim().length > 0 &&
    typeof item.country === 'string' &&
    /^[A-Z]{2}$/.test(item.country) &&
    typeof item.cityCode === 'string' &&
    /^[A-Z]{2}-[A-Z]{3}$/.test(item.cityCode) &&
    item.cityCode.startsWith(`${item.country}-`) &&
    (item.amenities === undefined ||
      (Array.isArray(item.amenities) &&
        item.amenities.every((value) => amenities.includes(value)))) &&
    Array.isArray(item.offeredRoomTypes) &&
    item.offeredRoomTypes.every((value) => roomTypes.includes(value)) &&
    categories.some((category) => category === item.category) &&
    typeof item.startingPricePerNight === 'number' &&
    Number.isFinite(item.startingPricePerNight) &&
    item.startingPricePerNight >= 0
  );
}

function matchesRequestedMarket(
  provider: ProviderResult,
  params: URLSearchParams,
) {
  const city = params.get('city');
  const country = params.get('country');
  const cityCode = params.get('cityCode');
  return (
    (city === null ||
      provider.city.trim().toLowerCase() === city.trim().toLowerCase()) &&
    (country === null || provider.country === country) &&
    (cityCode === null || provider.cityCode === cityCode)
  );
}

function readValidationError(value: unknown): ProviderSearchOutcome {
  if (typeof value !== 'object' || value === null) {
    return { kind: 'invalid', details: [] };
  }
  const error = value as {
    code?: unknown;
    details?: unknown;
    traceId?: unknown;
  };
  if (error.code !== 'VALIDATION_FAILED') {
    return { kind: 'invalid', details: [] };
  }
  const details: SearchValidationDetail[] = Array.isArray(error.details)
    ? error.details.filter(
        (detail): detail is SearchValidationDetail =>
          typeof detail === 'object' &&
          detail !== null &&
          'field' in detail &&
          typeof detail.field === 'string' &&
          'issue' in detail &&
          typeof detail.issue === 'string',
      )
    : [];
  return {
    kind: 'invalid',
    details,
    ...(typeof error.traceId === 'string' ? { traceId: error.traceId } : {}),
  };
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
    if (response.status === 400) {
      try {
        return readValidationError(await response.json());
      } catch {
        return { kind: 'invalid', details: [] };
      }
    }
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
      body.items.every(
        (item) => isProvider(item) && matchesRequestedMarket(item, params),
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
