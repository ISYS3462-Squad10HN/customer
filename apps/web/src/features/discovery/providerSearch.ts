import { badRequest } from './discoveryError';
import {
  listedAmenity,
  type ListingAmenity,
  categories,
  roomTypes,
} from './searchCriteria';
import { marketFor } from './destinations';
import { roomResourceId } from './roomList';

export type Branch = { branchId: string; name: string; address: string };

function validBranches(value: unknown): value is Branch[] {
  if (!Array.isArray(value) || !value.length) return false;
  const seen = new Set<string>();
  return value.every((branch) => {
    if (
      !branch ||
      typeof branch.branchId !== 'string' ||
      !roomResourceId.test(branch.branchId) ||
      typeof branch.name !== 'string' ||
      !branch.name.trim() ||
      typeof branch.address !== 'string' ||
      !branch.address.trim()
    )
      return false;
    const id = branch.branchId.toLowerCase();
    if (seen.has(id)) return false;
    seen.add(id);
    return true;
  });
}

export type ProviderResult = {
  branches?: Branch[];
  cityCode?: string;
  country?: string;
  providerId: string;
  providerName: string;
  amenities?: ListingAmenity[];
  offeredRoomTypes?: (typeof roomTypes)[number][];
  city?: string;
  category: (typeof categories)[number];
  startingPricePerNight: number;
  sourceSquadId?: string | null;
} & (
  | { stockBasis: 'STAY_AVAILABILITY'; totalAvailableRooms: number }
  | { stockBasis: 'CATALOGUE'; listedRoomCount: number }
);

export type ProviderSearchOutcome =
  | { kind: 'results'; providers: ProviderResult[]; nextCursor: string | null }
  | { kind: 'expired' }
  | { kind: 'invalid' }
  | { kind: 'unavailable' };

function isRoomCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function isProvider(
  value: unknown,
  code: string | null,
): value is ProviderResult {
  if (typeof value !== 'object' || value === null) return false;
  const item = value as Partial<ProviderResult> & {
    totalAvailableRooms?: unknown;
    listedRoomCount?: unknown;
  };
  const market = marketFor(code ?? '');
  const owner = market?.sourceSquadId;
  if (item.stockBasis === 'STAY_AVAILABILITY' && item.sourceSquadId != null)
    return false;
  if (code && !market) return false;
  if (!owner && item.stockBasis === 'CATALOGUE') return false;
  if (owner || item.branches !== undefined) {
    if (
      item.stockBasis !== 'CATALOGUE' ||
      !validBranches(item.branches) ||
      !code ||
      item.cityCode !== code ||
      item.city !== market?.city ||
      item.country !== code.slice(0, 2) ||
      !item.providerId ||
      !roomResourceId.test(item.providerId) ||
      !owner ||
      item.sourceSquadId !== owner
    )
      return false;
  }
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
    typeof item.providerId === 'string' &&
    item.providerId.length > 0 &&
    typeof item.providerName === 'string' &&
    (item.city === undefined || typeof item.city === 'string') &&
    (item.amenities === undefined ||
      (Array.isArray(item.amenities) &&
        item.amenities.every((value) =>
          listedAmenity(value, Boolean(owner)),
        ))) &&
    (item.offeredRoomTypes === undefined ||
      (Array.isArray(item.offeredRoomTypes) &&
        item.offeredRoomTypes.every((value) => roomTypes.includes(value)))) &&
    categories.some((category) => category === item.category) &&
    typeof item.startingPricePerNight === 'number' &&
    Number.isFinite(item.startingPricePerNight) &&
    item.startingPricePerNight >= 0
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
    const response = await fetch(`/api/providers/search?${params}`, {
      signal,
      headers: { Accept: 'application/json' },
    });
    if (response.status === 400) return badRequest(response, cursor !== null);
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
      body.items.every((item) => isProvider(item, params.get('cityCode')))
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
