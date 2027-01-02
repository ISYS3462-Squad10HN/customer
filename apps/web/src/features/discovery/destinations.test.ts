import { expect, test, vi } from 'vitest';
import { createHash } from 'node:crypto';
import ppMarketSnapshot from '../regional-events/pp-local-event-city-directory.tsv?raw';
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

test('pinned PP event links resolve in a normal non-fixture build without changing Discovery listing choices', async () => {
  vi.stubEnv('MODE', 'production');
  vi.stubEnv('VITE_TESTING_MARKETS', 'false');
  vi.stubEnv('DISCOVERY_FIXTURES', undefined);
  vi.stubEnv('VITE_PMS_MARKETS', '[]');
  vi.resetModules();
  try {
    const { marketFor, localCities } = await import('./destinations');
    const { parseLocalSearchHref } = await import('./searchCriteria');
    const { markets } = await import('../regional-events/eventMarkets');
    expect(createHash('sha256').update(ppMarketSnapshot).digest('hex')).toBe(
      'c0cb291b4c74838621a63ef39b5889de83dcbf7ca2117427deda61833617b577',
    );
    expect(markets).toHaveLength(1978);
    expect(localCities.map((m) => m.cityCode)).toEqual(['JP-TYO', 'KR-SEL']);
    for (const [city, country, code] of [
      ['Osaka', 'JP', 'JP-OSA'],
      ['Kyoto', 'JP', 'JP-KYO'],
      ['Busan', 'KR', 'KR-PUS'],
      ['Jeju', 'KR', 'KR-CJU'],
    ]) {
      expect(marketFor(code!)).toMatchObject({
        city,
        country,
        cityCode: code,
      });
      expect(marketFor(code!)?.hasSampleStays).toBeUndefined();
      expect(
        parseLocalSearchHref(
          `/search?city=${city}&country=${country}&cityCode=${code}`,
        ),
      ).toMatchObject({ kind: 'valid', criteria: { cityCode: code } });
      expect(
        parseLocalSearchHref(
          `/search?city=Unknown&country=${country}&cityCode=${code}`,
        ),
      ).toMatchObject({ kind: 'invalid' });
    }
    expect(marketFor('JP-ZZZ')).toBeUndefined();
    expect(marketFor('VN-HAN')).toBeUndefined();
  } finally {
    vi.unstubAllEnvs();
    vi.resetModules();
  }
});
