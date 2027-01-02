/// <reference types="vite/client" />
import snapshot from '../discovery/fixtures/markets.tsv?raw';
import type { EventMarket } from './eventWrite';

// Provider's registered JP/KR cities support dated requests, including valid empty results.
// Shared Discovery registrations do not supply an Event suggestion route.
export const markets: readonly EventMarket[] = snapshot
  .trim()
  .split(/\r?\n/)
  .map((row) => {
    const [cityCode, city] = row.split('\t');
    if (!cityCode || !/^(JP|KR)-[A-Z]{3}$/.test(cityCode) || !city)
      throw new Error('Invalid regional event market');
    const country = cityCode.slice(0, 2);
    return {
      cityCode,
      city,
      country,
      timeZone: country === 'JP' ? 'Asia/Tokyo' : 'Asia/Seoul',
    };
  });
