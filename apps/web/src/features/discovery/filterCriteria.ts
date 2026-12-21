import {
  amenities,
  categories,
  roomTypes,
  searchParams,
  parseSearchCriteria,
} from './searchCriteria';
import type { SearchCriteria } from './searchCriteria';

export const filterGroups = [
  { name: 'roomTypes', label: 'Room type', options: roomTypes },
  { name: 'categories', label: 'Provider category', options: categories },
  { name: 'amenities', label: 'Amenities', options: amenities },
] as const;

export const filterLabels: Record<
  (typeof filterGroups)[number]['options'][number],
  string
> = {
  BUNK_BED: 'Bunk bed',
  SINGLE_TWIN_BED: 'Single or twin bed',
  DOUBLE_BED: 'Double bed',
  RESORT: 'Resort',
  HOTEL: 'Hotel',
  MOTEL_HOSTEL: 'Motel or hostel',
  HOMESTAY: 'Homestay',
  FREE_WIFI: 'Wi-Fi',
  KITCHEN: 'Kitchen',
  WASHING_MACHINE: 'Washing machine',
  PETS_ALLOWED: 'Pets allowed',
};

export function activeFilters(criteria: SearchCriteria) {
  const active = criteria.q
    ? [{ name: 'q', value: criteria.q, label: criteria.q }]
    : [];
  if (criteria.matchMode)
    active.push({
      name: 'matchMode',
      value: criteria.matchMode,
      label: 'Full-text search',
    });
  for (const { name } of filterGroups) {
    for (const value of criteria[name])
      active.push({ name, value, label: filterLabels[value] });
  }
  return active;
}

export function clearFilters(criteria: SearchCriteria): SearchCriteria {
  return {
    ...criteria,
    q: undefined,
    matchMode: undefined,
    roomTypes: [],
    categories: [],
    amenities: [],
  };
}

export function removeFilter(
  criteria: SearchCriteria,
  name: string,
  value: string,
) {
  const params = searchParams(criteria);
  params.delete(name, value);
  return parseSearchCriteria(params);
}

const calendar = new Intl.DateTimeFormat('en-GB', {
  day: 'numeric',
  month: 'short',
  year: 'numeric',
  timeZone: 'UTC',
});

export function staySummary({
  checkInDate,
  checkOutDate,
  adults = 2,
  children = 0,
  roomQuantity = 1,
}: SearchCriteria) {
  const dates =
    checkInDate && checkOutDate
      ? calendar.formatRange(new Date(checkInDate), new Date(checkOutDate))
      : 'Flexible dates';
  const guests = adults + children;
  return [
    dates,
    guests + ' ' + (guests === 1 ? 'guest' : 'guests'),
    roomQuantity + ' ' + (roomQuantity === 1 ? 'room' : 'rooms'),
  ].join(' · ');
}
