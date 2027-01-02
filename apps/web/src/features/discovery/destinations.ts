/// <reference types="vite/client" />
import snapshot from './fixtures/markets.tsv?raw';
import testingPmsMarkets from './fixtures/pms-markets.json';
import { testingMarketsReady } from './testingMarketAvailability';
import { markets as approvedEventMarkets } from '../regional-events/eventMarkets';

export type Destination = {
  cityCode: string;
  country: string;
  city: string;
  region: string;
  native: string;
  timeZone?: string;
  nativeRegion?: string;
  hasSampleStays?: boolean;
};

const registered: Destination[] = [
  {
    cityCode: 'JP-TYO',
    country: 'JP',
    city: 'Tokyo',
    region: 'Tokyo',
    native: '東京都',
  },
  {
    cityCode: 'KR-SEL',
    country: 'KR',
    city: 'Seoul',
    region: 'Seoul',
    native: '서울특별시',
  },
];

const testingMarkets =
  import.meta.env.VITE_TESTING_MARKETS === 'true' && testingMarketsReady();

// The extended codes are a local CP proposal pending joint registration.
export const localCities: Destination[] =
  testingMarkets ||
  import.meta.env.DISCOVERY_FIXTURES ||
  import.meta.env.MODE === 'test'
    ? snapshot
        .trim()
        .split(/\r?\n/)
        .map((line) => {
          const [
            cityCode = '',
            city = '',
            region = '',
            native = '',
            ,
            nativeRegion,
            nightlyRate,
          ] = line.split('\t');
          return {
            cityCode,
            country: cityCode.slice(0, 2),
            city,
            region,
            native,
            nativeRegion,
            hasSampleStays: testingMarkets || Boolean(nightlyRate),
          };
        })
    : registered;

// Registered shared search link. Do not add a PMS listing to the local fixture catalogue.
const hanoi: Destination = {
  cityCode: 'VN-HAN',
  country: 'VN',
  city: 'Hanoi',
  region: 'Hanoi',
  native: 'Hà Nội',
};
// Only the public, reviewed PMS-API-01 items belong in the build. The server
// independently checks current registration and ownership before each lookup.
const owners: Record<string, string> = {
  VN: 'SQUAD-9',
  TH: 'SQUAD-9',
  FR: 'SQUAD-4',
  DE: 'SQUAD-4',
};

export function readSharedMarkets(raw: string): Destination[] {
  const items: unknown = JSON.parse(raw);
  if (!Array.isArray(items)) throw new Error('Expected PMS city list');
  const seen = new Set<string>();
  return items.map((item) => {
    const { cityCode, countryCode, name, squadCode, timeZone } = item ?? {};
    if (
      typeof cityCode !== 'string' ||
      !/^[A-Z]{2}-[A-Z]{3}$/.test(cityCode) ||
      countryCode !== cityCode.slice(0, 2) ||
      !Object.hasOwn(owners, countryCode) ||
      owners[countryCode] !== squadCode ||
      seen.has(cityCode) ||
      typeof name !== 'string' ||
      !name.trim() ||
      typeof timeZone !== 'string' ||
      !timeZone.includes('/')
    )
      throw new Error('Invalid PMS city registration');
    new Intl.DateTimeFormat('en', { timeZone }).format(0);
    seen.add(cityCode);
    return {
      cityCode,
      country: countryCode,
      city: name,
      region: name,
      native: name,
      timeZone,
    };
  });
}
const configured: string | undefined = import.meta.env.VITE_PMS_MARKETS;
const registeredShared =
  configured !== undefined
    ? readSharedMarkets(configured)
    : testingMarkets
      ? readSharedMarkets(JSON.stringify(testingPmsMarkets)).map((market) => ({
          ...market,
          region:
            testingPmsMarkets.find((item) => item.cityCode === market.cityCode)
              ?.region ?? market.city,
        }))
      : [];
export const searchableCities = [
  ...localCities,
  ...(configured === undefined && !testingMarkets
    ? import.meta.env.VITE_TESTING_MARKETS === 'true'
      ? []
      : [hanoi]
    : registeredShared),
];
export const countryChoices = [
  ...new Set(
    (configured === undefined && !testingMarkets
      ? localCities
      : searchableCities
    ).map((m) => m.country),
  ),
];
const markets = new Map(searchableCities.map((city) => [city.cityCode, city]));
// Allow exact city-code links from the pinned local Event directory. Keep the normal
// Discovery catalogue and fixture/sample search choices unchanged.
const approvedEventLinks = new Map<string, Destination>(
  approvedEventMarkets.map((market) => [
    market.cityCode,
    { ...market, region: market.city, native: market.city },
  ]),
);
export function marketFor(code: string) {
  return markets.get(code) ?? approvedEventLinks.get(code);
}
export function sharedMarketOwner(code: string) {
  const country = marketFor(code)?.country;
  return country === undefined ? undefined : owners[country];
}
// The legacy Hanoi link remains readable, but does not advertise live listings.
export function registeredSharedMarketOwner(code: string) {
  const market = registeredShared.find((entry) => entry.cityCode === code);
  return market ? owners[market.country] : undefined;
}
export const featuredCities = [
  'JP-TYO',
  'JP-KYO',
  'KR-PUS',
  'JP-OSA',
  'KR-CJU',
  'KR-SEL',
]
  .map((code) => markets.get(code))
  .filter((city) => city !== undefined);

const featuredMarketCodes = [
  'JP-TYO',
  'KR-SEL',
  'VN-HAN',
  'TH-BKK',
  'FR-PAR',
  'DE-BER',
];

// Pick one actual city per enabled country. Never promote the older Hanoi-link fallback.
export const homeCities = featuredMarketCodes.flatMap((code) => {
  const country = code.slice(0, 2);
  if (!countryChoices.includes(country)) return [];
  const city =
    marketFor(code) ??
    searchableCities.find((item) => item.country === country);
  return city ? [city] : [];
});
export function countryName(country: string) {
  if (country === 'VN') return 'Vietnam';
  if (country === 'TH') return 'Thailand';
  if (country === 'FR') return 'France';
  if (country === 'DE') return 'Germany';
  return country === 'JP' ? 'Japan' : 'South Korea';
}

function normalize(text: string) {
  return text
    .trim()
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .normalize('NFC')
    .replace(/[-,.'’\s]+/g, ' ');
}

const index = searchableCities.map((market) => {
  const { city, region, native, country, cityCode } = market;
  return {
    market,
    name: normalize(city),
    text: normalize(
      [
        city,
        native,
        region,
        market.nativeRegion,
        countryName(country),
        cityCode,
      ].join(' '),
    ),
  };
});
const sampleCities = localCities.filter((city) => city.hasSampleStays);
export function suggestions(value: string) {
  const term = normalize(value);
  if (!term) return sampleCities.length ? sampleCities : searchableCities;
  const words = term.split(' ');
  const matches = index.filter((entry) =>
    words.every((word) => entry.text.includes(word)),
  );
  function rank(name: string) {
    return name === term ? 0 : name.startsWith(term) ? 1 : 2;
  }
  return matches
    .sort(
      (a, b) =>
        rank(a.name) - rank(b.name) ||
        Number(Boolean(b.market.hasSampleStays)) -
          Number(Boolean(a.market.hasSampleStays)),
    )
    .map((entry) => entry.market);
}

const names = new Set<string>();
const duplicates = new Set<string>();
for (const market of searchableCities) {
  if (names.has(market.city)) duplicates.add(market.city);
  names.add(market.city);
}
export function destinationLabel(market: Destination) {
  return duplicates.has(market.city)
    ? market.city + ', ' + market.region
    : market.city;
}
export function resolveName(value: string) {
  const name = normalize(value);
  if (!name) return;
  const matches = index.filter(
    (entry) => entry.name === name || entry.market.native === value.trim(),
  );
  return matches.length === 1 ? matches[0]?.market : undefined;
}
