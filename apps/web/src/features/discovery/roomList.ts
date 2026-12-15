import { marketFor } from './destinations';
import {
  amenities,
  parseSearchCriteria,
  roomTypes,
  stayKeys,
} from './searchCriteria';
import type { SearchCriteria, StayCriteria } from './searchCriteria';

const roomResourceId = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

const lookupKeys = [
  'cityCode',
  'checkInDate',
  'checkOutDate',
  'roomQuantity',
] as const;

function stayParams(stay: StayCriteria, includePreferences = false) {
  const params = new URLSearchParams({ cityCode: stay.cityCode });
  for (const key of stayKeys) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  if (includePreferences)
    for (const key of ['roomTypes', 'amenities'] as const) {
      for (const option of stay[key] ?? []) params.append(key, option);
    }
  return params;
}

export function providerRoomsHref(providerId: string, stay: StayCriteria) {
  if (!roomResourceId.test(providerId)) return;
  return `/providers/${providerId}/rooms?${stayParams(stay, true)}`;
}

export function roomDetailHref(
  providerId: string,
  roomId: string,
  stay: StayCriteria,
) {
  if (!roomResourceId.test(providerId) || !roomResourceId.test(roomId)) return;
  return `/providers/${providerId}/rooms/${roomId}?${stayParams(stay, true)}`;
}

export function parseRoomListHref(href: string) {
  const url = new URL(href, 'https://roomscanner.invalid');
  const providerId = /^\/providers\/([^/]+)\/rooms\/?$/.exec(url.pathname)?.[1];
  if (!providerId || !roomResourceId.test(providerId)) return;
  const criteria = parseRoomStay(url.searchParams);
  return criteria ? { providerId, criteria } : undefined;
}

export function parseRoomDetailHref(href: string) {
  const url = new URL(href, 'https://roomscanner.invalid');
  const [, providerId, roomId] =
    /^\/providers\/([^/]+)\/rooms\/([^/]+)\/?$/.exec(url.pathname) ?? [];
  if (
    !providerId ||
    !roomId ||
    !roomResourceId.test(providerId) ||
    !roomResourceId.test(roomId)
  )
    return;
  const criteria = parseRoomStay(url.searchParams);
  return criteria ? { providerId, roomId, criteria } : undefined;
}

function parseRoomStay(search: URLSearchParams) {
  const cityCode = search.get('cityCode');
  const market = marketFor(cityCode ?? '');
  if (!market || search.getAll('cityCode').length !== 1) return;
  const params = new URLSearchParams({
    city: market.city,
    country: market.country,
    cityCode: market.cityCode,
  });
  for (const key of [...stayKeys, 'roomTypes', 'amenities']) {
    for (const value of search.getAll(key)) params.append(key, value);
  }
  const parsed = parseSearchCriteria(params);
  return parsed.kind === 'valid' ? parsed.criteria : undefined;
}

export type Room = {
  roomId: string;
  roomName: string;
  images?: string[];
  branchAddress?: string;
  roomType: (typeof roomTypes)[number];
  pricePerNight: number;
  amenities: (typeof amenities)[number][];
} & (
  | { stockBasis: 'STAY_AVAILABILITY'; availableQuantity: number }
  | { stockBasis: 'CATALOGUE'; listedQuantity: number }
);

export function matchesPreferences(room: Room, criteria: SearchCriteria) {
  return (
    (criteria.roomTypes.length > 0 || criteria.amenities.length > 0) &&
    (!criteria.roomTypes.length ||
      criteria.roomTypes.includes(room.roomType)) &&
    criteria.amenities.every((value) => room.amenities.includes(value)) &&
    (room.stockBasis === 'STAY_AVAILABILITY'
      ? room.availableQuantity
      : room.listedQuantity) >= (criteria.roomQuantity ?? 1)
  );
}

type RoomFailure = { kind: 'invalid' | 'missing' | 'unavailable' };
export type RoomListOutcome =
  { kind: 'results'; providerName: string; rooms: Room[] } | RoomFailure;
export type RoomDetailOutcome = { kind: 'detail'; room: Room } | RoomFailure;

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
    roomResourceId.test(room.roomId) &&
    typeof room.roomName === 'string' &&
    (room.branchAddress == null || typeof room.branchAddress === 'string') &&
    (room.images === undefined ||
      (Array.isArray(room.images) &&
        room.images.every((image) => typeof image === 'string'))) &&
    roomTypes.some((type) => type === room.roomType) &&
    typeof room.pricePerNight === 'number' &&
    Number.isFinite(room.pricePerNight) &&
    room.pricePerNight >= 0 &&
    Array.isArray(room.amenities) &&
    room.amenities.every((value) =>
      amenities.some((amenity) => amenity === value),
    ) &&
    (room.stockBasis === 'STAY_AVAILABILITY'
      ? isQuantity(room.availableQuantity)
      : room.stockBasis === 'CATALOGUE' && isQuantity(room.listedQuantity))
  );
}

export function roomListApiUrl(providerId: string, stay: StayCriteria) {
  return roomLookupUrl(`/api/providers/${providerId}/rooms`, stay, lookupKeys);
}

export function roomDetailApiUrl(
  providerId: string,
  roomId: string,
  stay: StayCriteria,
) {
  return roomLookupUrl(`/api/providers/${providerId}/rooms/${roomId}`, stay, [
    'cityCode',
    'checkInDate',
    'checkOutDate',
  ]);
}

function roomLookupUrl(
  path: string,
  stay: StayCriteria,
  keys: readonly (keyof StayCriteria)[],
) {
  const params = new URLSearchParams();
  for (const key of keys) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  return `${path}?${params}`;
}

async function fetchRoomResource<T>(
  url: string,
  signal: AbortSignal,
  read: (body: unknown) => T | undefined,
): Promise<T | RoomFailure> {
  try {
    const response = await fetch(url, {
      signal,
      headers: { Accept: 'application/json' },
    });
    if (response.status === 400) return { kind: 'invalid' };
    if (response.status === 404) return { kind: 'missing' };
    if (!response.ok) return { kind: 'unavailable' };

    return read(await response.json()) ?? { kind: 'unavailable' };
  } catch {
    return { kind: 'unavailable' };
  }
}

export function fetchRoomList(
  url: string,
  providerId: string,
  signal: AbortSignal,
): Promise<RoomListOutcome> {
  return fetchRoomResource(url, signal, (body) => {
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
        kind: 'results' as const,
        providerName: body.providerName,
        rooms: body.rooms,
      };
    }
    return undefined;
  });
}

export function fetchRoomDetail(
  url: string,
  roomId: string,
  signal: AbortSignal,
): Promise<RoomDetailOutcome> {
  return fetchRoomResource(url, signal, (body) =>
    isRoom(body) && body.roomId.toLowerCase() === roomId.toLowerCase()
      ? { kind: 'detail', room: body }
      : undefined,
  );
}

export function watchRoomResource<T>(
  load: (signal: AbortSignal) => Promise<T>,
  onResponse: (outcome: T) => void,
) {
  const request = new AbortController();
  void load(request.signal).then((outcome) => {
    if (!request.signal.aborted) onResponse(outcome);
  });
  return () => request.abort();
}

export function watchRoomList(
  url: string,
  providerId: string,
  onResponse: (outcome: RoomListOutcome) => void,
) {
  return watchRoomResource(
    (signal) => fetchRoomList(url, providerId, signal),
    onResponse,
  );
}

export type RoomSelection = NonNullable<ReturnType<typeof parseRoomDetailHref>>;

export function roomCheckoutHref({
  providerId,
  roomId,
  criteria,
}: RoomSelection) {
  const { checkInDate, checkOutDate, roomQuantity, adults, children } =
    criteria;
  if (
    !checkInDate ||
    !checkOutDate ||
    roomQuantity === undefined ||
    adults === undefined ||
    children === undefined ||
    roomQuantity > adults + children
  )
    return;

  const params = stayParams(criteria);
  params.set('providerId', providerId);
  params.set('roomId', roomId);
  return `/checkout?${params}`;
}

export function watchRoomSelection(
  { providerId, roomId, criteria }: RoomSelection,
  onDetail: (outcome: RoomDetailOutcome) => void,
  onProviderName: (name: string) => void,
) {
  const stopDetail = watchRoomResource(
    (signal) =>
      fetchRoomDetail(
        roomDetailApiUrl(providerId, roomId, criteria),
        roomId,
        signal,
      ),
    onDetail,
  );
  const providerUrl = roomListApiUrl(providerId, {
    cityCode: criteria.cityCode,
  });
  const stopProvider = watchRoomList(providerUrl, providerId, (outcome) => {
    if (outcome.kind === 'results') onProviderName(outcome.providerName);
  });
  return () => {
    stopDetail();
    stopProvider();
  };
}
