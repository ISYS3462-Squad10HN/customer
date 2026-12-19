import { expect, test } from 'vitest';
import {
  localCities,
  featuredCities,
  resolveName,
  suggestions,
  destinationLabel,
  marketFor,
} from './destinations';
import { parseLocalSearchHref, searchHref } from './searchCriteria';
import { providerRoomsHref, parseRoomListHref } from './roomList';

test('fixture markets have distinct codes and resolve consistently from links', () => {
  expect(new Set(localCities.map((m) => m.cityCode)).size).toBe(
    localCities.length,
  );
  expect(new Set(localCities.map(destinationLabel)).size).toBe(
    localCities.length,
  );
  expect(localCities.length).toBeGreaterThan(1900);
  for (const market of localCities) {
    expect(market.cityCode).toMatch(/^(JP|KR)-[A-Z]{3}$/);
    expect(market.region).toBeTruthy();
    expect(market.native).toBeTruthy();
    expect(marketFor(market.cityCode)).toBe(market);
  }
  for (const city of featuredCities) {
    const criteria = { ...city, roomTypes: [], categories: [], amenities: [] };
    const url = searchHref(criteria);
    expect(parseLocalSearchHref(url)).toMatchObject({
      kind: 'valid',
      criteria: { cityCode: city.cityCode },
    });
    const rooms = providerRoomsHref(
      '01a1f640-bc00-7cf6-bcad-121d5cd73070',
      criteria,
    )!;
    expect(parseRoomListHref(rooms)?.criteria.cityCode).toBe(city.cityCode);
  }
});
test('suggests sample destinations without hiding an exact unseeded city', () => {
  expect(suggestions('')).toHaveLength(29);
  expect(
    suggestions('Japan')
      .slice(0, 6)
      .every((m) => m.hasSampleStays),
  ).toBe(true);
  expect(suggestions('Abashiri')[0]).toMatchObject({
    city: 'Abashiri',
    hasSampleStays: false,
  });
});

test('searches country, region, native name and romanization, with exact city first', () => {
  expect(suggestions('kYŌto')[0]?.cityCode).toBe('JP-KYO');
  expect(suggestions('北海道')[0]?.city).toBe('Sapporo');
  expect(suggestions('Hokkaido sapporo')[0]?.city).toBe('Sapporo');
  expect(suggestions('jeju south korea')[0]?.cityCode).toBe('KR-CJU');
  expect(resolveName('부산광역시')?.city).toBe('Busan');
  expect(resolveName('京都市')?.city).toBe('Kyoto');
  expect(suggestions('does not exist')).toHaveLength(0);
  expect(resolveName('Goseong-gun')).toBeUndefined();
  expect(suggestions('Goseong-gun').map(destinationLabel)).toEqual([
    'Goseong-gun, Gangwon-do',
    'Goseong-gun, Gyeongsangnam-do',
  ]);
  expect(resolveName('Tomari Village')?.cityCode).toBe('JP-CNU');
  expect(marketFor('JP-CNV')).toBeUndefined();
});
