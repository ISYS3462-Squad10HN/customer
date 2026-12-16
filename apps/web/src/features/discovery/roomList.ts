import { badRequest } from './discoveryError';
import { marketFor } from './destinations';
import {
  listedAmenity,
  type ListingAmenity,
  parseSearchCriteria,
  roomTypes,
  stayKeys,
} from './searchCriteria';
import type { StayCriteria } from './searchCriteria';

export const roomResourceId = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;

const lookupKeys = [
  'cityCode',
  'checkInDate',
  'checkOutDate',
  'roomQuantity',
  'branchId',
] as const;

function stayParams(stay: StayCriteria) {
  const params = new URLSearchParams({ cityCode: stay.cityCode });
  for (const key of stayKeys) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  if (stay.branchId) params.set('branchId', stay.branchId);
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
  const branch = search.get('branchId');
  if (
    branch !== null &&
    (!market.sourceSquadId ||
      search.getAll('branchId').length !== 1 ||
      !roomResourceId.test(branch))
  )
    return;
  const parsed = parseSearchCriteria(params);
  if (parsed.kind !== 'valid') return;
  if (branch) parsed.criteria.branchId = branch;
  return parsed.criteria;
}

export type Room = {
  roomId: string;
  roomName: string;
  images?: string[];
  branchAddress?: string;
  branchId?: string;
  branchName?: string;
  sourceSquadId?: string;
  cityCode?: string;
  roomType: (typeof roomTypes)[number];
  pricePerNight: number;
  amenities: ListingAmenity[];
} & (
  | { stockBasis: 'STAY_AVAILABILITY'; availableQuantity: number }
  | { stockBasis: 'CATALOGUE'; listedQuantity: number }
);

type RoomFailure = { kind: 'expired' | 'invalid' | 'missing' | 'unavailable' };
export type RoomListOutcome =
  | {
      kind: 'results';
      providerName: string;
      rooms: Room[];
      nextCursor?: string | null;
    }
  | RoomFailure;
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
      listedAmenity(
        value,
        room.stockBasis === 'CATALOGUE' && room.sourceSquadId === 'SQUAD-9',
      ),
    ) &&
    (room.stockBasis === 'STAY_AVAILABILITY'
      ? isQuantity(room.availableQuantity)
      : room.stockBasis === 'CATALOGUE' && isQuantity(room.listedQuantity))
  );
}

function inMarket(room: Room, params: URLSearchParams, branchId?: string) {
  const code = params.get('cityCode') ?? '';
  const market = marketFor(code);
  if (!market || (room.cityCode !== undefined && room.cityCode !== code))
    return false;
  const owner = market.sourceSquadId;
  if (!owner) return !branchId && room.sourceSquadId == null;
  return (
    room.stockBasis === 'CATALOGUE' &&
    !('availableQuantity' in room) &&
    room.sourceSquadId === owner &&
    room.cityCode === code &&
    typeof room.branchName === 'string' &&
    room.branchName.trim().length > 0 &&
    Boolean(room.branchAddress?.trim()) &&
    typeof room.branchId === 'string' &&
    roomResourceId.test(room.branchId) &&
    (!branchId || room.branchId.toLowerCase() === branchId.toLowerCase())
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
    if (response.status === 400)
      return badRequest(
        response,
        new URL(url, 'https://roomscanner.invalid').searchParams.has('cursor'),
      );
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
  const params = new URL(url, 'https://roomscanner.invalid').searchParams;
  const branch = params.get('branchId') ?? undefined;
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
      body.rooms.every(isRoom) &&
      body.rooms.every((room) => inMarket(room, params, branch)) &&
      (!('nextCursor' in body) ||
        body.nextCursor === null ||
        (typeof body.nextCursor === 'string' &&
          body.nextCursor.trim().length > 0 &&
          body.rooms.length > 0))
    ) {
      return {
        kind: 'results' as const,
        providerName: body.providerName,
        rooms: body.rooms,
        ...('nextCursor' in body && {
          nextCursor:
            typeof body.nextCursor === 'string' ? body.nextCursor : null,
        }),
      };
    }
    return undefined;
  });
}

export function fetchRoomDetail(
  url: string,
  roomId: string,
  signal: AbortSignal,
  branchId?: string,
): Promise<RoomDetailOutcome> {
  const params = new URL(url, 'https://roomscanner.invalid').searchParams;
  return fetchRoomResource(url, signal, (body) =>
    isRoom(body) &&
    inMarket(body, params, branchId) &&
    body.roomId.toLowerCase() === roomId.toLowerCase()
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
  if (criteria.branchId || marketFor(criteria.cityCode)?.sourceSquadId) return;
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
        criteria.branchId,
      ),
    onDetail,
  );
  const providerUrl = roomListApiUrl(providerId, {
    cityCode: criteria.cityCode,
    branchId: criteria.branchId,
  });
  const stopProvider = watchRoomList(providerUrl, providerId, (outcome) => {
    if (outcome.kind === 'results') onProviderName(outcome.providerName);
  });
  return () => {
    stopDetail();
    stopProvider();
  };
}
