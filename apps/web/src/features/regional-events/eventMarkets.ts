/// <reference types="vite/client" />
import snapshot from './pp-local-event-city-directory.tsv?raw';
import type { EventMarket } from './eventWrite';

// The same exact pinned PP source used by Event; no fixture or PMS catalogue fallback.
export function parseEventMarkets(raw: string): readonly EventMarket[] {
  const seen = new Set<string>();
  return raw
    .replace(/\r?\n$/, '')
    .split(/\r?\n/)
    .map((line) => {
      const [cityCode = '', city = '', timeZone = '', ...extra] =
        line.split('\t');
      const country = cityCode.slice(0, 2);
      if (
        !/^(JP|KR)-[A-Z]{3}$/.test(cityCode) ||
        !city ||
        city !== city.trim() ||
        [...city].length > 100 ||
        timeZone !== (country === 'JP' ? 'Asia/Tokyo' : 'Asia/Seoul') ||
        extra.length ||
        seen.has(cityCode)
      )
        throw new Error('Invalid pinned Provider market directory');
      seen.add(cityCode);
      return { city, country, cityCode, timeZone };
    });
}

export const markets = parseEventMarkets(snapshot);
