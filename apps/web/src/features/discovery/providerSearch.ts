import { requestApi } from '../../shared/http';
import { registeredSharedMarketOwner } from './destinations';
import { readRatingSummary, type RatingSummary } from './ratingSummary';
import {
  resourceId,
  failureInfo,
  watchDiscovery,
  type FailureInfo,
} from './discoveryRequest';
import { amenities, categories, roomTypes } from './searchCriteria';

export type ProviderResult = {
  providerId: string;
  providerName: string;
  amenities?: (typeof amenities)[number][];
  offeredRoomTypes?: (typeof roomTypes)[number][];
  city?: string;
  country?: string;
  cityCode?: string;
  category: (typeof categories)[number];
  startingPricePerNight: number;
  sourceSquadId?: string | null;
  rating?: RatingSummary;
} & (
  | { stockBasis: 'STAY_AVAILABILITY'; totalAvailableRooms: number }
  | { stockBasis: 'CATALOGUE'; listedRoomCount: number }
);

export type ProviderSearchOutcome =
  | { kind: 'results'; providers: ProviderResult[]; nextCursor: string | null }
  | ({ kind: 'invalid' } & FailureInfo)
  | ({ kind: 'unavailable' } & FailureInfo);

function isRoomCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

// A country check can reject a forged reply. Only the server resolves the city registry.
function validOwner(item: Partial<ProviderResult>): boolean {
  switch (item.country) {
    case 'JP':
    case 'KR':
      return item.sourceSquadId == null;
    case 'VN':
    case 'TH':
      return (
        item.sourceSquadId === 'SQUAD-9' && item.stockBasis === 'CATALOGUE'
      );
    case 'FR':
    case 'DE':
      return (
        item.sourceSquadId === 'SQUAD-4' && item.stockBasis === 'CATALOGUE'
      );
    default:
      return false;
  }
}

function isProvider(
  value: unknown,
  params: URLSearchParams,
): value is ProviderResult {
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
    validOwner(item) &&
    typeof item.providerId === 'string' &&
    resourceId.test(item.providerId) &&
    typeof item.providerName === 'string' &&
    item.providerName.trim().length > 0 &&
    typeof item.city === 'string' &&
    item.city.trim().length > 0 &&
    typeof item.country === 'string' &&
    /^[A-Z]{2}$/.test(item.country) &&
    typeof item.cityCode === 'string' &&
    /^[A-Z]{2}-[A-Z]{3}$/.test(item.cityCode) &&
    item.cityCode.startsWith(item.country + '-') &&
    (['city', 'country', 'cityCode'] as const).every(
      (key) => !params.has(key) || params.get(key) === item[key],
    ) &&
    (item.amenities === undefined ||
      (Array.isArray(item.amenities) &&
        item.amenities.every((value) => amenities.includes(value)))) &&
    Array.isArray(item.offeredRoomTypes) &&
    item.offeredRoomTypes.every((value) => roomTypes.includes(value)) &&
    categories.some((category) => category === item.category) &&
    typeof item.startingPricePerNight === 'number' &&
    Number.isFinite(item.startingPricePerNight) &&
    item.startingPricePerNight >= 0 &&
    Number(item.startingPricePerNight.toFixed(2)) === item.startingPricePerNight
  );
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
    const response = await requestApi(`/api/providers/search?${params}`, {
      signal,
      headers: { Accept: 'application/json' },
    });
    if (!response.ok)
      return {
        kind: response.status === 400 ? 'invalid' : 'unavailable',
        ...(await failureInfo(response)),
      };
    const body: unknown = await response.json();
    if (
      typeof body === 'object' &&
      body !== null &&
      (params.has('matchMode')
        ? 'matchMode' in body &&
          body.matchMode === 'FULL_TEXT_V1' &&
          params.get('matchMode') === body.matchMode
        : !('matchMode' in body) || body.matchMode === 'EXACT') &&
      'items' in body &&
      'hasMore' in body &&
      'nextCursor' in body &&
      typeof body.hasMore === 'boolean' &&
      (body.nextCursor === null ||
        (typeof body.nextCursor === 'string' && body.nextCursor.length > 0)) &&
      body.hasMore === (body.nextCursor !== null) &&
      Array.isArray(body.items) &&
      (!body.hasMore || body.items.length > 0) &&
      body.items.every((value): value is ProviderResult =>
        isProvider(value, params),
      )
    ) {
      return {
        kind: 'results',
        providers: body.items.map(({ rating: raw, ...provider }) => {
          const owner = registeredSharedMarketOwner(provider.cityCode!);
          const rating =
            owner && provider.sourceSquadId === owner
              ? readRatingSummary(raw)
              : undefined;
          return rating ? { ...provider, rating } : provider;
        }),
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
  return watchDiscovery<ProviderSearchOutcome>(
    (signal) => fetchProviderSearch(query, signal, cursor),
    onResponse,
  );
}
