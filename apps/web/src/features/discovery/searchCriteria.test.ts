import { expect, test } from 'vitest';
import {
  parseLocalSearchHref,
  parseSearchCriteria,
  readStayForm,
  searchHref,
} from './searchCriteria';

const tokyo = 'city=Tokyo&country=JP&cityCode=JP-TYO';
const stay = '&checkInDate=2027-01-12&checkOutDate=2027-01-15';

test('restores a Tokyo stay and repeated filters from a shareable Search URL', () => {
  const input = new URLSearchParams(
    `${tokyo}${stay}&roomQuantity=1&adults=2&children=0` +
      '&roomTypes=DOUBLE_BED&amenities=FREE_WIFI&amenities=KITCHEN&cursor=old',
  );
  const parsed = parseSearchCriteria(input);
  expect(parsed.kind).toBe('valid');
  if (parsed.kind !== 'valid') return;

  const restored = new URL(
    searchHref(parsed.criteria),
    'https://roomscanner.invalid',
  );
  expect(restored.pathname).toBe('/search');
  expect(restored.searchParams.get('children')).toBe('0');
  expect(restored.searchParams.getAll('amenities')).toEqual([
    'FREE_WIFI',
    'KITCHEN',
  ]);
  expect(restored.searchParams.has('cursor')).toBe(false);
  expect(parseSearchCriteria(restored.searchParams)).toEqual(parsed);
});

test('allows a city-only link and keeps an empty Search distinct from invalid criteria', () => {
  expect(parseSearchCriteria(new URLSearchParams())).toEqual({ kind: 'empty' });
  expect(parseSearchCriteria(new URLSearchParams(tokyo))).toMatchObject({
    kind: 'valid',
    criteria: { cityCode: 'JP-TYO', roomTypes: [], amenities: [] },
  });
  expect(parseSearchCriteria(new URLSearchParams('city=Tokyo'))).toEqual({
    kind: 'invalid',
    field: 'country',
  });
});

test.each([
  [tokyo.replace('JP-TYO', 'KR-SEL'), 'cityCode'],
  [`${tokyo}&city=Seoul`, 'city'],
  [`${tokyo}&checkInDate=2027-02-29&checkOutDate=2027-03-02`, 'checkInDate'],
  [`${tokyo}&checkInDate=2027-01-12`, 'checkOutDate'],
  [`${tokyo}&checkInDate=2027-01-12&checkOutDate=2027-01-12`, 'checkOutDate'],
  [`${tokyo}&roomQuantity=21`, 'roomQuantity'],
  [`${tokyo}&adults=1.5`, 'adults'],
  [`${tokyo}&children=-1`, 'children'],
  [`${tokyo}&q=${'x'.repeat(101)}`, 'q'],
  [`${tokyo}&categories=CRUISE`, 'categories'],
  [`${tokyo}&roomTypes=DOUBLE`, 'roomTypes'],
  [`${tokyo}&amenities=WIFI`, 'amenities'],
])('rejects invalid submitted criteria in %s', (query, field) => {
  expect(parseSearchCriteria(new URLSearchParams(query))).toEqual({
    kind: 'invalid',
    field,
  });
});

test('rejects a city name or country that does not match the selected demo market', () => {
  expect(
    parseLocalSearchHref('/search?city=Kyoto&country=JP&cityCode=JP-TYO'),
  ).toEqual({ kind: 'invalid', field: 'cityCode' });
  expect(
    parseLocalSearchHref('/search?city=Seoul&country=KR&cityCode=KR-SEL'),
  ).toMatchObject({ kind: 'valid' });
});

test('replacing stay dates preserves selected filters and resolves the city from the form market', () => {
  const parsed = parseSearchCriteria(
    new URLSearchParams(`${tokyo}${stay}&amenities=KITCHEN`),
  );
  expect(parsed.kind).toBe('valid');
  if (parsed.kind !== 'valid') return;
  const form = new FormData();
  expect(readStayForm(form, parsed.criteria)).toEqual({
    kind: 'invalid',
    field: 'cityCode',
  });
  form.set('cityCode', 'KR-SEL');
  form.set('children', '0');
  const next = readStayForm(form, parsed.criteria);
  expect(next).toMatchObject({
    kind: 'valid',
    criteria: {
      city: 'Seoul',
      country: 'KR',
      children: 0,
      amenities: ['KITCHEN'],
    },
  });
  if (next.kind === 'valid') expect(next.criteria.checkInDate).toBeUndefined();
});

test('submitted Search filters replace the previous values and can all be cleared', () => {
  const parsed = parseSearchCriteria(
    new URLSearchParams(`${tokyo}&q=old&categories=HOTEL&amenities=FREE_WIFI`),
  );
  expect(parsed.kind).toBe('valid');
  if (parsed.kind !== 'valid') return;
  const form = new FormData();
  form.set('cityCode', 'JP-TYO');
  form.set('q', ' Tokyo ');
  form.append('amenities', 'KITCHEN');
  form.append('amenities', 'PETS_ALLOWED');
  expect(readStayForm(form, parsed.criteria)).toMatchObject({
    kind: 'valid',
    criteria: {
      q: 'Tokyo',
      categories: [],
      amenities: ['KITCHEN', 'PETS_ALLOWED'],
    },
  });
  form.delete('amenities');
  form.set('q', '');
  expect(readStayForm(form, parsed.criteria)).toMatchObject({
    kind: 'valid',
    criteria: { q: undefined, amenities: [] },
  });
});
