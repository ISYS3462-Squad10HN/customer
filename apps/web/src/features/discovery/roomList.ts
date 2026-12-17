import { marketFor } from './destinations';
import {
  amenities,
  categories,
  parseSearchCriteria,
  roomTypes,
  stayKeys,
} from './searchCriteria';
import type { StayCriteria } from './searchCriteria';

const roomResourceId = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

const lookupKeys = [
  'cityCode',
  'checkInDate',
  'checkOutDate',
  'roomQuantity',
] as const;

function stayParams(stay: StayCriteria) {
  const params = new URLSearchParams({ cityCode: stay.cityCode });
  for (const key of stayKeys) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  return params;
}

export function providerRoomsHref(providerId: string, stay: StayCriteria) {
  if (!roomResourceId.test(providerId)) return;
  return `/providers/${providerId}/rooms?${stayParams(stay)}`;
}

export function roomDetailHref(
  providerId: string,
  roomId: string,
  stay: StayCriteria,
) {
  if (!roomResourceId.test(providerId) || !roomResourceId.test(roomId)) return;
  return `/providers/${providerId}/rooms/${roomId}?${stayParams(stay)}`;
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
  for (const key of stayKeys) {
    for (const value of search.getAll(key)) params.append(key, value);
  }
  const parsed = parseSearchCriteria(params);
  return parsed.kind === 'valid' ? parsed.criteria : undefined;
}

export type Room = {
  roomId: string;
  roomName: string;
  images: string[];
  discountPolicy: null | {
    policyId: string;
    packageName: string;
    discountPercentage: number;
    eligibleMembership: 'PREMIUM';
  };
  branchId?: string;
  branchAddress?: string;
  roomType: (typeof roomTypes)[number];
  pricePerNight: number;
  amenities: (typeof amenities)[number][];
} & (
  | { stockBasis: 'STAY_AVAILABILITY'; availableQuantity: number }
  | { stockBasis: 'CATALOGUE'; listedQuantity: number }
);

type RoomFailure = { kind: 'invalid' | 'missing' | 'unavailable' };
export type RoomListOutcome =
  { kind: 'results'; providerName: string; rooms: Room[] } | RoomFailure;
export type RoomDetailOutcome = { kind: 'detail'; room: Room } | RoomFailure;

function isQuantity(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function isImage(value: unknown): value is string {
  if (typeof value !== 'string' || value.trim() !== value) return false;
  try {
    new URL(value);
    return true;
  } catch {
    return false;
  }
}

function isDiscount(value: unknown): boolean {
  if (value === null) return true;
  if (typeof value !== 'object') return false;
  const policy = value as Partial<NonNullable<Room['discountPolicy']>>;
  return (
    typeof policy.policyId === 'string' &&
    typeof policy.packageName === 'string' &&
    typeof policy.discountPercentage === 'number' &&
    Number.isFinite(policy.discountPercentage) &&
    policy.discountPercentage > 0 &&
    policy.discountPercentage <= 100 &&
    policy.eligibleMembership === 'PREMIUM'
  );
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
    (room.branchId === undefined ||
      (typeof room.branchId === 'string' &&
        roomResourceId.test(room.branchId))) &&
    (room.branchAddress === undefined ||
      typeof room.branchAddress === 'string') &&
    Array.isArray(room.images) &&
    room.images.every(isImage) &&
    isDiscount(room.discountPolicy) &&
    roomTypes.some((type) => type === room.roomType) &&
    typeof room.pricePerNight === 'number' &&
    Number.isFinite(room.pricePerNight) &&
    room.pricePerNight >= 0 &&
    Array.isArray(room.amenities) &&
    room.amenities.every((value) =>
      amenities.some((amenity) => amenity === value),
    ) &&
    (room.stockBasis === 'STAY_AVAILABILITY'
      ? isQuantity(room.availableQuantity) && !('listedQuantity' in room)
      : room.stockBasis === 'CATALOGUE' &&
        isQuantity(room.listedQuantity) &&
        !('availableQuantity' in room) &&
        room.discountPolicy === null)
  );
}

function consistentRooms(rooms: Room[]): boolean {
  const ids = new Set<string>();
  const addresses = new Map<string, string>();
  for (const room of rooms) {
    const id = room.roomId.toLowerCase();
    if (ids.has(id)) return false;
    ids.add(id);
    if (room.branchId !== undefined && room.branchAddress !== undefined) {
      const branch = room.branchId.toLowerCase();
      if (addresses.has(branch) && addresses.get(branch) !== room.branchAddress)
        return false;
      addresses.set(branch, room.branchAddress);
    }
  }
  return true;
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
      'category' in body &&
      categories.some((category) => category === body.category) &&
      'rooms' in body &&
      Array.isArray(body.rooms) &&
      body.rooms.every(isRoom) &&
      consistentRooms(body.rooms)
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
