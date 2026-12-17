import { marketFor } from './destinations';
import {
  amenities,
  parseSearchCriteria,
  roomTypes,
  stayKeys,
} from './searchCriteria';
import type { StayCriteria } from './searchCriteria';

const roomResourceId = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

export function isPpId(value: unknown): value is string {
  return typeof value === 'string' && roomResourceId.test(value);
}

const lookupKeys = [
  'cityCode',
  'checkInDate',
  'checkOutDate',
  'roomQuantity',
  'adults',
  'children',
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
  branchId: string | undefined,
  stay: StayCriteria,
) {
  if (
    !roomResourceId.test(providerId) ||
    !roomResourceId.test(roomId) ||
    (branchId !== undefined && !roomResourceId.test(branchId))
  )
    return;
  const params = new URLSearchParams();
  if (branchId) params.set('branchId', branchId);
  stayParams(stay).forEach((value, key) => params.append(key, value));
  return `/providers/${providerId}/rooms/${roomId}?${params}`;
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
  const branchId = url.searchParams.get('branchId');
  if (
    url.searchParams.getAll('branchId').length > 1 ||
    (branchId !== null && !roomResourceId.test(branchId))
  )
    return;
  const criteria = parseRoomStay(url.searchParams);
  return criteria
    ? { providerId, roomId, ...(branchId ? { branchId } : {}), criteria }
    : undefined;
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
  branchId: string;
  roomName: string;
  images: string[];
  branchAddress?: string | null;
  roomType: (typeof roomTypes)[number];
  pricePerNight: number;
  amenities: (typeof amenities)[number][];
  discountPolicy: DiscountPolicy;
} & (
  | {
      stockBasis: 'STAY_AVAILABILITY';
      availableQuantity: number;
      listedQuantity?: never;
    }
  | {
      stockBasis: 'CATALOGUE';
      listedQuantity: number;
      availableQuantity?: never;
    }
);

type DiscountPolicy = {
  policyId: string;
  packageName: string;
  discountPercentage: number;
  eligibleMembership: 'PREMIUM';
} | null;

type RoomFailure = { kind: 'invalid' | 'missing' | 'unavailable' };
export type RoomListOutcome =
  { kind: 'results'; providerName: string; rooms: Room[] } | RoomFailure;
export type RoomDetailOutcome = { kind: 'detail'; room: Room } | RoomFailure;

function isQuantity(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function isDiscountPolicy(value: unknown): value is DiscountPolicy {
  if (value === null) return true;
  if (typeof value !== 'object') return false;
  const policy = value as Partial<Exclude<DiscountPolicy, null>>;
  return (
    typeof policy.policyId === 'string' &&
    policy.policyId.trim().length > 0 &&
    typeof policy.packageName === 'string' &&
    policy.packageName.trim().length > 0 &&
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
    typeof room.branchId === 'string' &&
    roomResourceId.test(room.branchId) &&
    typeof room.roomName === 'string' &&
    room.roomName.trim().length > 0 &&
    (room.branchAddress == null ||
      (typeof room.branchAddress === 'string' &&
        room.branchAddress.trim().length > 0)) &&
    Array.isArray(room.images) &&
    room.images.every((image) => typeof image === 'string') &&
    roomTypes.some((type) => type === room.roomType) &&
    typeof room.pricePerNight === 'number' &&
    Number.isFinite(room.pricePerNight) &&
    room.pricePerNight >= 0 &&
    Array.isArray(room.amenities) &&
    room.amenities.every((value) =>
      amenities.some((amenity) => amenity === value),
    ) &&
    'discountPolicy' in room &&
    isDiscountPolicy(room.discountPolicy) &&
    (room.stockBasis === 'STAY_AVAILABILITY'
      ? isQuantity(room.availableQuantity) && !('listedQuantity' in room)
      : room.stockBasis === 'CATALOGUE' &&
        isQuantity(room.listedQuantity) &&
        !('availableQuantity' in room) &&
        room.discountPolicy === null)
  );
}

function hasUniqueRoomsAndAddresses(rooms: readonly Room[]) {
  const roomIds = new Set<string>();
  const branchAddresses = new Map<string, string | null>();
  for (const room of rooms) {
    const roomId = room.roomId.toLowerCase();
    if (roomIds.has(roomId)) return false;
    roomIds.add(roomId);

    const branchId = room.branchId.toLowerCase();
    const normalizedAddress = room.branchAddress?.trim().toLowerCase() ?? null;
    if (
      branchAddresses.has(branchId) &&
      branchAddresses.get(branchId) !== normalizedAddress
    )
      return false;
    branchAddresses.set(branchId, normalizedAddress);
  }
  return true;
}

function isValidRoomList(value: unknown): value is Room[] {
  if (!Array.isArray(value)) return false;
  const rooms = value.filter(isRoom);
  return rooms.length === value.length && hasUniqueRoomsAndAddresses(rooms);
}

export function roomListApiUrl(providerId: string, stay: StayCriteria) {
  return roomLookupUrl(`/api/providers/${providerId}/rooms`, stay, lookupKeys);
}

export function roomDetailApiUrl(
  providerId: string,
  roomId: string,
  branchId: string | undefined,
  stay: StayCriteria,
) {
  const params = new URLSearchParams();
  if (branchId) params.set('branchId', branchId);
  for (const key of ['cityCode', ...stayKeys] as const) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  return `/api/providers/${providerId}/rooms/${roomId}?${params}`;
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
      isValidRoomList(body.rooms)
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
  branchId: string | undefined,
  signal: AbortSignal,
): Promise<RoomDetailOutcome> {
  return fetchRoomResource(url, signal, (body) =>
    isRoom(body) &&
    body.roomId.toLowerCase() === roomId.toLowerCase() &&
    (branchId === undefined ||
      body.branchId.toLowerCase() === branchId.toLowerCase())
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
  { providerId, roomId, branchId, criteria }: RoomSelection,
  onDetail: (outcome: RoomDetailOutcome) => void,
  onProviderName: (name: string) => void,
) {
  const stopDetail = watchRoomResource(
    (signal) =>
      fetchRoomDetail(
        roomDetailApiUrl(providerId, roomId, branchId, criteria),
        roomId,
        branchId,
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
