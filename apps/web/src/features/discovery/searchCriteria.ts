import { marketFor } from './destinations';
export const roomTypes = ['BUNK_BED', 'SINGLE_TWIN_BED', 'DOUBLE_BED'] as const;
export const categories = [
  'RESORT',
  'HOTEL',
  'MOTEL_HOSTEL',
  'HOMESTAY',
] as const;
export const amenities = [
  'FREE_WIFI',
  'KITCHEN',
  'WASHING_MACHINE',
  'PETS_ALLOWED',
] as const;

// A partner can return more amenities than the common request filters support.
const catalogueAmenities = [
  ...amenities,
  'AIR_CONDITIONING',
  'PRIVATE_BATHROOM',
  'DISABLED_FACILITIES',
] as const;
export type ListingAmenity = (typeof catalogueAmenities)[number];

export function listedAmenity(
  value: unknown,
  partner: boolean,
): value is ListingAmenity {
  return (partner ? catalogueAmenities : amenities).some(
    (key) => key === value,
  );
}

type RoomType = (typeof roomTypes)[number];
type Category = (typeof categories)[number];
type Amenity = (typeof amenities)[number];

export type SearchCriteria = {
  city: string;
  country: string;
  cityCode: string;
  checkInDate?: string;
  checkOutDate?: string;
  roomQuantity?: number;
  adults?: number;
  children?: number;
  q?: string;
  matchMode?: 'ANY' | 'ALL';
  // Room navigation only, never a provider-search filter.
  branchId?: string;
  roomTypes: RoomType[];
  categories: Category[];
  amenities: Amenity[];
};

const singleValueKeys = [
  'city',
  'country',
  'cityCode',
  'checkInDate',
  'checkOutDate',
  'roomQuantity',
  'adults',
  'children',
  'q',
  'matchMode',
] as const;

export const stayKeys = [
  'checkInDate',
  'checkOutDate',
  'roomQuantity',
  'adults',
  'children',
] as const;

export type StayCriteria = Pick<
  SearchCriteria,
  'cityCode' | 'branchId' | (typeof stayKeys)[number]
>;

type InvalidField =
  (typeof singleValueKeys)[number] | 'roomTypes' | 'categories' | 'amenities';
type SearchCriteriaResult =
  | { kind: 'empty' }
  | { kind: 'invalid'; field: InvalidField }
  | { kind: 'valid'; criteria: SearchCriteria };

function isCalendarDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(`${value}T00:00:00Z`);
  return (
    Number.isFinite(date.valueOf()) && date.toISOString().slice(0, 10) === value
  );
}

function readCount(value: string | null, min: number, max: number) {
  if (value === null) return undefined;
  if (!/^\d+$/.test(value)) return null;
  const count = Number(value);
  return count >= min && count <= max ? count : null;
}

function readOptions<T extends string>(
  params: URLSearchParams,
  name: string,
  allowed: readonly T[],
) {
  const values = [...new Set(params.getAll(name))];
  return values.every((value): value is T =>
    allowed.some((option) => option === value),
  )
    ? values
    : null;
}

export function parseSearchCriteria(
  params: URLSearchParams,
): SearchCriteriaResult {
  if (params.size === 0) return { kind: 'empty' };
  for (const field of singleValueKeys) {
    if (params.getAll(field).length > 1) return { kind: 'invalid', field };
  }

  const city = params.get('city')?.trim();
  const country = params.get('country');
  const cityCode = params.get('cityCode');
  if (!city || city.length > 100) return { kind: 'invalid', field: 'city' };
  if (!country || !/^[A-Z]{2}$/.test(country))
    return { kind: 'invalid', field: 'country' };
  if (
    !cityCode ||
    !/^[A-Z]{2}-[A-Z]{3}$/.test(cityCode) ||
    !cityCode.startsWith(`${country}-`)
  ) {
    return { kind: 'invalid', field: 'cityCode' };
  }

  const checkInDate = params.get('checkInDate');
  const checkOutDate = params.get('checkOutDate');
  if (checkInDate !== null || checkOutDate !== null) {
    if (!checkInDate || !isCalendarDate(checkInDate))
      return { kind: 'invalid', field: 'checkInDate' };
    if (
      !checkOutDate ||
      !isCalendarDate(checkOutDate) ||
      checkOutDate <= checkInDate
    ) {
      return { kind: 'invalid', field: 'checkOutDate' };
    }
  }

  const roomQuantity = readCount(params.get('roomQuantity'), 1, 20);
  const adults = readCount(params.get('adults'), 1, 30);
  const children = readCount(params.get('children'), 0, 30);
  if (roomQuantity === null) return { kind: 'invalid', field: 'roomQuantity' };
  if (adults === null) return { kind: 'invalid', field: 'adults' };
  if (children === null) return { kind: 'invalid', field: 'children' };
  const matchMode = params.get('matchMode');
  if (
    matchMode !== null &&
    matchMode !== 'ALL' &&
    (matchMode !== 'ANY' || !marketFor(cityCode)?.sourceSquadId)
  ) {
    return { kind: 'invalid', field: 'matchMode' };
  }
  const q = params.get('q')?.trim();
  if (q && q.length > 100) return { kind: 'invalid', field: 'q' };

  const selectedRoomTypes = readOptions(params, 'roomTypes', roomTypes);
  const selectedCategories = readOptions(params, 'categories', categories);
  const selectedAmenities = readOptions(params, 'amenities', amenities);
  if (!selectedRoomTypes) return { kind: 'invalid', field: 'roomTypes' };
  if (!selectedCategories) return { kind: 'invalid', field: 'categories' };
  if (!selectedAmenities) return { kind: 'invalid', field: 'amenities' };

  return {
    kind: 'valid',
    criteria: {
      city,
      country,
      cityCode,
      checkInDate: checkInDate ?? undefined,
      checkOutDate: checkOutDate ?? undefined,
      roomQuantity,
      adults,
      children,
      q: q || undefined,
      ...(matchMode && { matchMode }),
      roomTypes: selectedRoomTypes,
      categories: selectedCategories,
      amenities: selectedAmenities,
    },
  };
}

export function searchParams(criteria: SearchCriteria): URLSearchParams {
  const params = new URLSearchParams();
  for (const key of singleValueKeys) {
    const value = criteria[key];
    if (value !== undefined) params.set(key, String(value));
  }
  for (const key of ['roomTypes', 'categories', 'amenities'] as const) {
    for (const value of criteria[key]) params.append(key, value);
  }
  return params;
}

export function searchHref(criteria: SearchCriteria): string {
  return `/search?${searchParams(criteria)}`;
}

export function parseLocalSearchHref(href: string): SearchCriteriaResult {
  const parsed = parseSearchCriteria(
    new URL(href, 'https://roomscanner.invalid').searchParams,
  );
  if (parsed.kind !== 'valid') return parsed;
  const { city, cityCode, country } = parsed.criteria;
  const market = marketFor(cityCode);
  return market?.city === city && market.country === country
    ? parsed
    : { kind: 'invalid', field: 'cityCode' };
}

export function readStayForm(
  form: FormData,
  initial?: SearchCriteria,
): SearchCriteriaResult {
  const city = marketFor(String(form.get('cityCode') ?? ''));
  if (!city) return { kind: 'invalid', field: 'cityCode' };

  const params = initial ? searchParams(initial) : new URLSearchParams();
  if (city.cityCode !== initial?.cityCode) {
    if (params.get('matchMode') === 'ANY') params.delete('q');
    params.delete('matchMode');
  }
  params.set('city', city.city);
  params.set('country', city.country);
  params.set('cityCode', city.cityCode);
  for (const key of stayKeys) {
    const value = form.get(key);
    if (typeof value === 'string' && value) params.set(key, value);
    else params.delete(key);
  }
  if (form.has('q')) return replaceFilters(params, form);
  return parseSearchCriteria(params);
}

export function readFilterForm(form: FormData, criteria: SearchCriteria) {
  return replaceFilters(searchParams(criteria), form);
}

function replaceFilters(params: URLSearchParams, form: FormData) {
  if (form.has('matchMode'))
    params.set('matchMode', String(form.get('matchMode')));
  params.set('q', String(form.get('q') ?? ''));
  for (const key of ['roomTypes', 'categories', 'amenities']) {
    params.delete(key);
    for (const value of form.getAll(key)) params.append(key, String(value));
  }
  return parseSearchCriteria(params);
}
