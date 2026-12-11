import {
  localCities,
  parseSearchCriteria,
  roomTypes,
  stayKeys,
} from './searchCriteria';
import type { StayCriteria } from './searchCriteria';

const providerIdPattern = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

const lookupKeys = [
  'cityCode',
  'checkInDate',
  'checkOutDate',
  'roomQuantity',
] as const;

export function providerRoomsHref(providerId: string, stay: StayCriteria) {
  if (!providerIdPattern.test(providerId)) return;
  const params = new URLSearchParams({ cityCode: stay.cityCode });
  for (const key of stayKeys) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  return `/providers/${providerId}/rooms?${params}`;
}

export function parseRoomListHref(href: string) {
  const url = new URL(href, 'https://roomscanner.invalid');
  const providerId = /^\/providers\/([^/]+)\/rooms\/?$/.exec(url.pathname)?.[1];
  if (!providerId || !providerIdPattern.test(providerId)) return;

  const cityCode = url.searchParams.get('cityCode');
  const market = localCities.find((city) => city.cityCode === cityCode);
  if (!market || url.searchParams.getAll('cityCode').length !== 1) return;
  const params = new URLSearchParams({ ...market });
  for (const key of stayKeys) {
    for (const value of url.searchParams.getAll(key)) params.append(key, value);
  }
  const parsed = parseSearchCriteria(params);
  return parsed.kind === 'valid'
    ? { providerId, criteria: parsed.criteria }
    : undefined;
}

type Room = {
  roomId: string;
  roomName: string;
  roomType: (typeof roomTypes)[number];
  pricePerNight: number;
} & (
  | { stockBasis: 'STAY_AVAILABILITY'; availableQuantity: number }
  | { stockBasis: 'CATALOGUE'; listedQuantity: number }
);

export type RoomListOutcome =
  | { kind: 'results'; providerName: string; rooms: Room[] }
  | { kind: 'invalid' | 'missing' | 'unavailable' };

function isQuantity(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function isRoom(value: unknown): value is Room {
  if (typeof value !== 'object' || value === null) return false;
  const room = value as Partial<Room> & {
    availableQuantity?: unknown;
    listedQuantity?: unknown;
  };
  return (
    typeof room.roomId === 'string' &&
    providerIdPattern.test(room.roomId) &&
    typeof room.roomName === 'string' &&
    roomTypes.some((type) => type === room.roomType) &&
    typeof room.pricePerNight === 'number' &&
    Number.isFinite(room.pricePerNight) &&
    room.pricePerNight >= 0 &&
    (room.stockBasis === 'STAY_AVAILABILITY'
      ? isQuantity(room.availableQuantity)
      : room.stockBasis === 'CATALOGUE' && isQuantity(room.listedQuantity))
  );
}

export function roomListApiUrl(providerId: string, stay: StayCriteria) {
  const params = new URLSearchParams();
  for (const key of lookupKeys) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  return `/api/providers/${providerId}/rooms?${params}`;
}

export async function fetchRoomList(
  url: string,
  providerId: string,
  signal: AbortSignal,
): Promise<RoomListOutcome> {
  try {
    const response = await fetch(url, {
      signal,
      headers: { Accept: 'application/json' },
    });
    if (response.status === 400) return { kind: 'invalid' };
    if (response.status === 404) return { kind: 'missing' };
    if (!response.ok) return { kind: 'unavailable' };

    const body: unknown = await response.json();
    if (
      typeof body === 'object' &&
      body !== null &&
      'providerId' in body &&
      typeof body.providerId === 'string' &&
      body.providerId.toLowerCase() === providerId.toLowerCase() &&
      'providerName' in body &&
      typeof body.providerName === 'string' &&
      'rooms' in body &&
      Array.isArray(body.rooms) &&
      body.rooms.every(isRoom)
    ) {
      return {
        kind: 'results',
        providerName: body.providerName,
        rooms: body.rooms,
      };
    }
  } catch {
    // A transport or decoding error uses the same retry path as an unavailable source.
  }
  return { kind: 'unavailable' };
}

export function watchRoomList(
  url: string,
  providerId: string,
  onResponse: (outcome: RoomListOutcome) => void,
) {
  const request = new AbortController();
  void fetchRoomList(url, providerId, request.signal).then((outcome) => {
    if (!request.signal.aborted) onResponse(outcome);
  });
  return () => request.abort();
}
