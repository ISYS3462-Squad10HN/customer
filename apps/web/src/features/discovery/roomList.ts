import { requestApi } from '../../shared/http';
import {
  resourceId as roomResourceId,
  watchDiscovery,
  failureInfo,
  type FailureInfo,
} from './discoveryRequest';
import {
  marketFor,
  sharedMarketOwner,
  registeredSharedMarketOwner,
} from './destinations';
import { readRatingSummary, type RatingSummary } from './ratingSummary';
import {
  amenities,
  categories,
  parseSearchCriteria,
  roomTypes,
  stayKeys,
} from './searchCriteria';
import type { SearchCriteria, StayCriteria } from './searchCriteria';

const lookupKeys = [
  'cityCode',
  'checkInDate',
  'checkOutDate',
  'roomQuantity',
] as const;

const partyKeys = ['adults', 'children'] as const;

function sendRoomParty(stay: StayCriteria) {
  return (
    import.meta.env.VITE_PP_ROOM_PARTY === 'true' &&
    /^(JP|KR)-/.test(stay.cityCode)
  );
}

function stayParams(stay: StayCriteria, includePreferences = false) {
  const params = new URLSearchParams({ cityCode: stay.cityCode });
  for (const key of stayKeys) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  if (includePreferences && stay.matchMode)
    params.set('matchMode', stay.matchMode);
  if (includePreferences && stay.q) params.set('q', stay.q);
  if (includePreferences)
    for (const key of ['roomTypes', 'categories', 'amenities'] as const) {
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
  branchId?: string,
) {
  if (branchId !== undefined && !roomResourceId.test(branchId)) return;
  if (!roomResourceId.test(providerId) || !roomResourceId.test(roomId)) return;
  const params = stayParams(stay, true);
  if (branchId) params.set('branchId', branchId);
  return `/providers/${providerId}/rooms/${roomId}?${params}`;
}

export function parseRoomListHref(href: string) {
  const url = new URL(href, 'https://roomscanner.invalid');
  const providerId = /^\/providers\/([^/]+)\/rooms\/?$/.exec(url.pathname)?.[1];
  if (!providerId || !roomResourceId.test(providerId)) return;
  if (url.searchParams.has('branchId')) return;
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
  const ids = url.searchParams.getAll('branchId');
  if (ids.length > 1 || (ids.length === 1 && !roomResourceId.test(ids[0]!)))
    return;
  return criteria
    ? { providerId, roomId, criteria, branchId: ids[0] }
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
  for (const key of [
    ...stayKeys,
    'q',
    'matchMode',
    'categories',
    'roomTypes',
    'amenities',
  ]) {
    for (const value of search.getAll(key)) params.append(key, value);
  }
  const parsed = parseSearchCriteria(params);
  return parsed.kind === 'valid' ? parsed.criteria : undefined;
}

type RoomDiscountPolicy = {
  policyId: string;
  packageName: string;
  discountPercentage: number;
  eligibleMembership: 'PREMIUM';
};

export type Room = {
  roomId: string;
  roomName: string;
  images?: string[];
  discountPolicy?: RoomDiscountPolicy | null;
  branchId?: string;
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
    (Boolean(sharedMarketOwner(criteria.cityCode)) ||
      (room.stockBasis === 'STAY_AVAILABILITY'
        ? room.availableQuantity
        : room.listedQuantity) >= (criteria.roomQuantity ?? 1))
  );
}

type RoomFailure = {
  kind: 'invalid' | 'missing' | 'stayUnavailable' | 'unavailable';
} & FailureInfo;
export type RoomListOutcome =
  | {
      kind: 'results';
      providerName: string;
      rooms: Room[];
      rating?: RatingSummary;
    }
  | RoomFailure;
export type RoomDetailOutcome =
  { kind: 'branchChanged' } | { kind: 'detail'; room: Room } | RoomFailure;

function isQuantity(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function validPolicy(value: unknown): value is RoomDiscountPolicy | null {
  if (value === null) return true;
  if (!value || typeof value !== 'object') return false;
  const p = value as Record<string, unknown>;
  return (
    typeof p.policyId === 'string' &&
    typeof p.packageName === 'string' &&
    p.eligibleMembership === 'PREMIUM' &&
    typeof p.discountPercentage === 'number' &&
    p.discountPercentage > 0 &&
    p.discountPercentage <= 100
  );
}

function isRoom(value: unknown, hasStayDates: boolean): value is Room {
  if (typeof value !== 'object' || value === null) return false;
  const room = value as Partial<Room> & {
    availableQuantity?: unknown;
    listedQuantity?: unknown;
  };
  return (
    typeof room.roomId === 'string' &&
    roomResourceId.test(room.roomId) &&
    typeof room.roomName === 'string' &&
    room.roomName.trim().length > 0 &&
    (room.branchId === undefined ||
      (typeof room.branchId === 'string' &&
        roomResourceId.test(room.branchId))) &&
    (room.branchAddress === undefined ||
      (typeof room.branchAddress === 'string' &&
        room.branchAddress.trim().length > 0)) &&
    Array.isArray(room.images) &&
    room.images.every(
      (image) =>
        typeof image === 'string' &&
        image.trim() === image &&
        URL.canParse(image),
    ) &&
    roomTypes.some((type) => type === room.roomType) &&
    typeof room.pricePerNight === 'number' &&
    Number.isFinite(room.pricePerNight) &&
    room.pricePerNight >= 0 &&
    Number(room.pricePerNight.toFixed(2)) === room.pricePerNight &&
    Array.isArray(room.amenities) &&
    room.amenities.every((value) =>
      amenities.some((amenity) => amenity === value),
    ) &&
    (room.stockBasis === 'STAY_AVAILABILITY'
      ? hasStayDates &&
        !('listedQuantity' in room) &&
        validPolicy(room.discountPolicy) &&
        isQuantity(room.availableQuantity)
      : room.stockBasis === 'CATALOGUE' &&
        !('availableQuantity' in room) &&
        room.discountPolicy === null &&
        isQuantity(room.listedQuantity))
  );
}

export function roomListApiUrl(providerId: string, stay: StayCriteria) {
  const params = roomLookupParams(
    stay,
    sharedMarketOwner(stay.cityCode)
      ? ['cityCode']
      : sendRoomParty(stay)
        ? [...lookupKeys, ...partyKeys]
        : lookupKeys,
  );
  return `/api/providers/${providerId}/rooms?${params}`;
}

export function roomDetailApiUrl(
  providerId: string,
  roomId: string,
  stay: StayCriteria,
  branchId?: string,
) {
  const params = roomLookupParams(
    stay,
    sharedMarketOwner(stay.cityCode)
      ? ['cityCode']
      : sendRoomParty(stay)
        ? [...lookupKeys, ...partyKeys]
        : ['cityCode', 'checkInDate', 'checkOutDate'],
  );
  const country = marketFor(stay.cityCode)?.country;
  // API #35: keep the local PP browser field off until paired acceptance.
  if (
    (import.meta.env.VITE_PP_ROOM_DETAIL_BRANCH === 'true' ||
      sendRoomParty(stay)) &&
    (country === 'JP' || country === 'KR') &&
    branchId
  )
    params.set('branchId', branchId);
  return `/api/providers/${providerId}/rooms/${roomId}?${params}`;
}

function roomLookupParams(
  stay: StayCriteria,
  keys: readonly (keyof StayCriteria)[],
) {
  const params = new URLSearchParams();
  for (const key of keys) {
    if (stay[key] !== undefined) params.set(key, String(stay[key]));
  }
  return params;
}

async function fetchRoomResource<T>(
  url: string,
  signal: AbortSignal,
  read: (
    body: unknown,
    hasStayDates: boolean,
    cityCode: string,
  ) => T | undefined,
  acceptsStayRefusal = false,
): Promise<T | RoomFailure> {
  try {
    const response = await requestApi(url, {
      signal,
      headers: { Accept: 'application/json' },
    });
    if (!response.ok) {
      const failure = await failureInfo(response);
      return {
        kind:
          response.status === 400
            ? 'invalid'
            : response.status === 404
              ? 'missing'
              : acceptsStayRefusal && failure.roomUnavailable
                ? 'stayUnavailable'
                : 'unavailable',
        ...failure,
      };
    }
    const { searchParams } = new URL(url, 'https://roomscanner.invalid');
    const cityCode = searchParams.get('cityCode') ?? '';
    const hasStayDates = Boolean(
      !sharedMarketOwner(cityCode) &&
      searchParams.get('checkInDate') &&
      searchParams.get('checkOutDate'),
    );
    return (
      read(await response.json(), hasStayDates, cityCode) ?? {
        kind: 'unavailable',
      }
    );
  } catch {
    return { kind: 'unavailable' };
  }
}

function consistentBranches(rooms: Room[]) {
  const addresses = new Map<string, string | undefined>();
  for (const room of rooms) {
    const id = room.branchId?.toLowerCase();
    // Unknown legacy branches cannot be grouped by address.
    if (!id) continue;
    const address = room.branchAddress;
    if (addresses.has(id) && addresses.get(id) !== address) return false;
    addresses.set(id, address);
  }
  return true;
}

export function fetchRoomList(
  url: string,
  providerId: string,
  signal: AbortSignal,
): Promise<RoomListOutcome> {
  return fetchRoomResource(url, signal, (body, hasStayDates, cityCode) => {
    if (
      typeof body === 'object' &&
      body !== null &&
      'providerId' in body &&
      typeof body.providerId === 'string' &&
      body.providerId.toLowerCase() === providerId.toLowerCase() &&
      'providerName' in body &&
      typeof body.providerName === 'string' &&
      body.providerName.trim() !== '' &&
      'category' in body &&
      categories.some((c) => c === body.category) &&
      'rooms' in body &&
      Array.isArray(body.rooms) &&
      body.rooms.every((room) => isRoom(room, hasStayDates)) &&
      consistentBranches(body.rooms) &&
      new Set(body.rooms.map((room) => room.roomId.toLowerCase())).size ===
        body.rooms.length
    ) {
      const rating =
        registeredSharedMarketOwner(cityCode) && 'rating' in body
          ? readRatingSummary(body.rating)
          : undefined;
      return {
        kind: 'results' as const,
        providerName: body.providerName,
        rooms: body.rooms,
        ...(rating && { rating }),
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
  const params = new URLSearchParams(url.split('?')[1]);
  const acceptsStayRefusal =
    /^(JP|KR)-/.test(params.get('cityCode') ?? '') &&
    (params.has('adults') || params.has('roomQuantity'));
  return fetchRoomResource(
    url,
    signal,
    (body, hasStayDates) =>
      isRoom(body, hasStayDates) &&
      (!('providerId' in body) ||
        (typeof body.providerId === 'string' &&
          body.providerId.toLowerCase() ===
            url.split('/')[3]?.toLowerCase())) &&
      body.roomId.toLowerCase() === roomId.toLowerCase()
        ? { kind: 'detail', room: body }
        : undefined,
    acceptsStayRefusal,
  );
}

export function watchRoomList(
  url: string,
  providerId: string,
  onResponse: (outcome: RoomListOutcome) => void,
) {
  return watchDiscovery(
    (signal) => fetchRoomList(url, providerId, signal),
    onResponse,
  );
}

export type RoomSelection = NonNullable<ReturnType<typeof parseRoomDetailHref>>;

export function roomCheckoutHref(selection: RoomSelection) {
  if (sharedMarketOwner(selection.criteria.cityCode)) return;
  return checkoutHrefForStay(selection);
}

export function partnerRoomCheckoutHref(selection: RoomSelection, room: Room) {
  if (
    !registeredSharedMarketOwner(selection.criteria.cityCode) ||
    room.stockBasis !== 'CATALOGUE' ||
    room.roomId.toLowerCase() !== selection.roomId.toLowerCase() ||
    (selection.branchId &&
      room.branchId?.toLowerCase() !== selection.branchId.toLowerCase())
  )
    return;
  return checkoutHrefForStay(selection);
}

function checkoutHrefForStay({
  providerId,
  roomId,
  criteria,
  branchId,
}: RoomSelection) {
  if (
    !roomResourceId.test(providerId) ||
    !roomResourceId.test(roomId) ||
    (branchId !== undefined && !roomResourceId.test(branchId))
  )
    return;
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
  if (branchId) params.set('branchId', branchId);
  return `/checkout?${params}`;
}

export function checkoutSelection(href: string) {
  const params = new URL(href, 'https://roomscanner.invalid').searchParams;
  if (['providerId', 'roomId'].some((key) => params.getAll(key).length !== 1))
    return;
  const providerId = params.get('providerId')!,
    roomId = params.get('roomId')!;
  if (!roomResourceId.test(providerId) || !roomResourceId.test(roomId)) return;
  const branches = params.getAll('branchId');
  if (
    branches.length > 1 ||
    (branches[0] !== undefined && !roomResourceId.test(branches[0]))
  )
    return;
  const branchId = branches[0];
  const criteria = parseRoomStay(params);
  if (criteria && roomCheckoutHref({ providerId, roomId, criteria, branchId }))
    return { providerId, roomId, criteria, branchId };
  return undefined;
}

export function watchRoomSelection(
  { providerId, roomId, criteria, branchId }: RoomSelection,
  onDetail: (outcome: RoomDetailOutcome) => void,
  onProviderName: (name: string) => void,
) {
  const stopDetail = watchDiscovery(
    (signal) =>
      fetchRoomDetail(
        roomDetailApiUrl(providerId, roomId, criteria, branchId),
        roomId,
        signal,
      ),
    (outcome) => {
      if (
        outcome.kind === 'detail' &&
        branchId &&
        outcome.room.branchId?.toLowerCase() !== branchId.toLowerCase()
      ) {
        onDetail({ kind: 'branchChanged' });
        return;
      }
      onDetail(outcome);
    },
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
