import { readSharedMarkets } from '../../shared/registeredMarkets';
import type { EventMarket } from './eventWrite';

// Never infer registrations from Testing fixtures, shortcut links or saved events.

export const markets: readonly EventMarket[] = [
  { city: 'Seoul', country: 'KR', cityCode: 'KR-SEL', timeZone: 'Asia/Seoul' },
  { city: 'Tokyo', country: 'JP', cityCode: 'JP-TYO', timeZone: 'Asia/Tokyo' },
  ...readSharedMarkets(import.meta.env.VITE_PMS_MARKETS ?? '[]'),
];
