import { afterEach, expect, test, vi } from 'vitest';
import {
  initializeTestingMarkets,
  testingMarketsReady,
} from './testingMarketAvailability';

afterEach(() => vi.unstubAllEnvs());

test('normal builds never probe the fixture endpoints', async () => {
  vi.stubEnv('VITE_TESTING_MARKETS', 'false');
  const fetcher = vi.fn<typeof fetch>();
  await initializeTestingMarkets(fetcher);
  expect(fetcher).not.toHaveBeenCalled();
});

test('Testing hides expanded markets if any owner is unavailable or mismatched', async () => {
  vi.stubEnv('VITE_TESTING_MARKETS', 'true');
  const fetcher = vi.fn<typeof fetch>(async (url) => {
    const query = new URL(String(url), 'http://localhost').searchParams;
    const cityCode = query.get('cityCode');
    const owner =
      cityCode?.startsWith('VN-') || cityCode?.startsWith('TH-')
        ? 'SQUAD-9'
        : cityCode?.startsWith('FR-') || cityCode?.startsWith('DE-')
          ? 'SQUAD-4'
          : undefined;
    return Response.json({
      items: [{ cityCode, providerId: 'test', sourceSquadId: owner }],
    });
  });
  await initializeTestingMarkets(fetcher);
  expect(testingMarketsReady()).toBe(true);
  expect(fetcher).toHaveBeenCalledTimes(6);
  await initializeTestingMarkets(async () => Response.json({ items: [] }));
  expect(testingMarketsReady()).toBe(false);
  await initializeTestingMarkets(async () => {
    throw new Error('offline');
  });
  expect(testingMarketsReady()).toBe(false);
  await initializeTestingMarkets(async () =>
    Response.json({
      items: [
        { cityCode: 'FR-PAR', providerId: 'test', sourceSquadId: 'SQUAD-9' },
      ],
    }),
  );
  expect(testingMarketsReady()).toBe(false);
});
