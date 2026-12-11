import { categories } from './searchCriteria';

export type ProviderResult = {
  providerId: string;
  providerName: string;
  category: (typeof categories)[number];
  totalAvailableRooms: number;
  startingPricePerNight: number;
};

export type ProviderSearchOutcome =
  | { kind: 'results'; providers: ProviderResult[] }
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
): Promise<ProviderSearchOutcome> {
  try {
    const response = await fetch(`/api/providers/search?${query}`, {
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
      (body.hasMore
        ? typeof body.nextCursor === 'string' && body.nextCursor.length > 0
        : body.nextCursor === null) &&
      Array.isArray(body.items) &&
      body.items.every(isProvider)
    ) {
      return { kind: 'results', providers: body.items };
    }
  } catch {
    // A transport or decoding failure is retryable, just like an unavailable source.
  }
  return { kind: 'unavailable' };
}

export function watchProviderSearch(
  query: string,
  onResponse: (outcome: ProviderSearchOutcome) => void,
) {
  const request = new AbortController();
  void fetchProviderSearch(query, request.signal).then((response) => {
    if (!request.signal.aborted) onResponse(response);
  });
  return () => request.abort();
}
