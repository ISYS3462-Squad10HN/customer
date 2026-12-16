/// <reference types="vite/client" />
import snapshot from './fixtures/markets.tsv?raw';

export type Destination = {
  cityCode: string;
  country: string;
  city: string;
  region: string;
  native: string;
  nativeRegion?: string;
  hasSampleStays?: boolean;
  sourceSquadId?: string;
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

// The extended codes are a local CP proposal pending joint registration.
export const localCities: Destination[] =
  import.meta.env.DEV &&
  (import.meta.env.DISCOVERY_FIXTURES || import.meta.env.MODE === 'test')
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
            hasSampleStays: Boolean(nightlyRate),
          };
        })
    : registered;

// Only expose registered partner markets. Demo data stays out of production bundles.
export const demoPartner =
  import.meta.env.DEV &&
  (import.meta.env.DISCOVERY_FIXTURES || import.meta.env.MODE === 'test');
const destinations: Destination[] = demoPartner
  ? [
      ...localCities,
      {
        cityCode: 'VN-DAD',
        country: 'VN',
        city: 'Da Nang',
        region: 'Da Nang',
        native: 'Đà Nẵng',
        sourceSquadId: 'SQUAD-9',
      },
    ]
  : localCities;
const markets = new Map(destinations.map((city) => [city.cityCode, city]));
export function marketFor(code: string) {
  return markets.get(code);
}
export const featuredCities = [
  'JP-TYO',
  'JP-KYO',
  'KR-PUS',
  'JP-OSA',
  'KR-CJU',
  'KR-SEL',
]
  .map(marketFor)
  .filter((city) => city !== undefined);
export function countryName(country: string) {
  return (
    (
      {
        JP: 'Japan',
        KR: 'South Korea',
        VN: 'Vietnam',
        TH: 'Thailand',
      } as Record<string, string>
    )[country] ?? country
  );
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

const index = destinations.map((market) => {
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
  if (!term) return sampleCities.length ? sampleCities : localCities;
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
for (const market of localCities) {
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
