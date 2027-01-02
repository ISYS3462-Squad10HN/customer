import type { EventMarket } from './eventWrite';

// Only these markets have a dated suggestion route. Discovery registration alone is insufficient.
export const markets: readonly EventMarket[] = [
  { city: 'Seoul', country: 'KR', cityCode: 'KR-SEL', timeZone: 'Asia/Seoul' },
  { city: 'Tokyo', country: 'JP', cityCode: 'JP-TYO', timeZone: 'Asia/Tokyo' },
];
