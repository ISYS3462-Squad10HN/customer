import { amenities, categories, roomTypes } from './searchCriteria';

export type ProviderResult = {
  providerId: string;
  providerName: string;
  amenities?: (typeof amenities)[number][];
  offeredRoomTypes?: (typeof roomTypes)[number][];
  city?: string;
  category: (typeof categories)[number];
  totalAvailableRooms: number;
  startingPricePerNight: number;
};

export type ProviderSearchOutcome =
  | { kind: 'results'; providers: ProviderResult[]; nextCursor: string | null }
  | { kind: 'invalid' }
  | { kind: 'unavailable' };

function isProvider(value: unknown): value is ProviderResult {
  if (typeof value !== 'object' || value === null) return false;
  const item = value as Partial<ProviderResult> & { stockBasis?: string };
  return (
    item.stockBasis === 'STAY_AVAILABILITY' &&
    typeof item.providerId === 'string' &&
    item.providerId.length > 0 &&
    typeof item.providerName === 'string' &&
    (item.city === undefined || typeof item.city === 'string') &&
    (item.amenities === undefined ||
      (Array.isArray(item.amenities) &&
        item.amenities.every((value) => amenities.includes(value)))) &&
    (item.offeredRoomTypes === undefined ||
      (Array.isArray(item.offeredRoomTypes) &&
        item.offeredRoomTypes.every((value) => roomTypes.includes(value)))) &&
    categories.some((category) => category === item.category) &&
    typeof item.totalAvailableRooms === 'number' &&
    Number.isInteger(item.totalAvailableRooms) &&
    item.totalAvailableRooms >= 0 &&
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
    if (response.status === 400) return { kind: 'invalid' };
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
      body.items.every(isProvider)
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
