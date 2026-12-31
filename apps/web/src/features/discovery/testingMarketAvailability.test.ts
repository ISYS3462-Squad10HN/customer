import { afterEach, expect, test, vi } from 'vitest';
import {
  initializeTestingMarkets,
  testingMarketsReady,
} from './testingMarketAvailability';

afterEach(() => vi.unstubAllEnvs());

const providerId = '01a1f640-bc00-7cf6-bcad-121d5cd73070';
const roomId = '01a1f640-bc00-7cf6-bcad-121d5cd73071';
const branchId = '01a1f640-bc00-7cf6-bcad-121d5cd73072';
const room = {
  roomId,
  branchId,
  roomName: 'Fixture room',
  stockBasis: 'CATALOGUE',
  listedQuantity: 1,
};

function fixture(url: Parameters<typeof fetch>[0]) {
  const { pathname, searchParams: query } = new URL(
    String(url),
    'http://localhost',
  );
  const cityCode = query.get('cityCode');
  const owner =
    cityCode?.startsWith('VN-') || cityCode?.startsWith('TH-')
      ? 'SQUAD-9'
      : cityCode?.startsWith('FR-') || cityCode?.startsWith('DE-')
        ? 'SQUAD-4'
        : undefined;
  if (pathname.endsWith('/search'))
    return Response.json({
      items: [{ cityCode, providerId, sourceSquadId: owner }],
    });
  if (pathname.endsWith('/rooms'))
    return Response.json({ providerId, rooms: [room] });
  return Response.json(room);
}

test('normal builds never probe the fixture endpoints', async () => {
  vi.stubEnv('VITE_TESTING_MARKETS', 'false');
  const fetcher = vi.fn<typeof fetch>();
  await initializeTestingMarkets(fetcher);
  expect(fetcher).not.toHaveBeenCalled();
});

test('Testing hides expanded markets if any owner is unavailable or mismatched', async () => {
  vi.stubEnv('VITE_TESTING_MARKETS', 'true');
  const fetcher = vi.fn<typeof fetch>(async (url) => fixture(url));
  await initializeTestingMarkets(fetcher);
  expect(testingMarketsReady()).toBe(true);
  expect(fetcher).toHaveBeenCalledTimes(18);
  await initializeTestingMarkets(async () => Response.json({ items: [] }));
  expect(testingMarketsReady()).toBe(false);
  await initializeTestingMarkets(async () => {
    throw new Error('offline');
  });
  expect(testingMarketsReady()).toBe(false);
  await initializeTestingMarkets(async () =>
    Response.json({
      items: [{ cityCode: 'FR-PAR', providerId, sourceSquadId: 'SQUAD-9' }],
    }),
  );
  expect(testingMarketsReady()).toBe(false);
});

test.each(['JP-SPK', 'KR-PUS', 'VN-HAN', 'TH-BKK', 'FR-PAR', 'DE-BER'])(
  'search-ready %s does not advertise expanded markets when its room path is unavailable',
  async (cityCode) => {
    vi.stubEnv('VITE_TESTING_MARKETS', 'true');
    for (const failedPath of ['/rooms', '/' + roomId]) {
      const fetcher = vi.fn<typeof fetch>(async (url) => {
        const parsed = new URL(String(url), 'http://localhost');
        if (
          parsed.searchParams.get('cityCode') === cityCode &&
          parsed.pathname.endsWith(failedPath)
        )
          return new Response(null, { status: 503 });
        return fixture(url);
      });
      await initializeTestingMarkets(fetcher);
      expect(testingMarketsReady()).toBe(false);
    }
  },
);

test('a wrong provider, malformed catalogue or mismatched detail cannot prove readiness', async () => {
  vi.stubEnv('VITE_TESTING_MARKETS', 'true');
  const malformed = [
    ['/rooms', { providerId: 'other', rooms: [room] }],
    ['/rooms', { providerId, rooms: null }],
    ['/rooms', { providerId, rooms: [] }],
    ['/rooms', { providerId, rooms: [{ ...room, roomId: '../other' }] }],
    ['/rooms', { providerId, rooms: [{ ...room, branchId: 'invalid' }] }],
    [
      '/rooms',
      { providerId, rooms: [{ ...room, stockBasis: 'STAY_AVAILABILITY' }] },
    ],
    ['/rooms', { providerId, rooms: [{ ...room, roomName: 1 }] }],
    ['/rooms', { providerId, rooms: [{ ...room, roomName: '' }] }],
    ['/rooms', { providerId, rooms: [{ ...room, listedQuantity: null }] }],
    ['/rooms', { providerId, rooms: [{ ...room, listedQuantity: 0.5 }] }],
    ['/rooms', { providerId, rooms: [{ ...room, listedQuantity: -1 }] }],
    ['/' + roomId, { ...room, roomId: providerId }],
    ['/' + roomId, { ...room, branchId: providerId }],
    ['/' + roomId, null],
  ] as const;
  for (const [path, response] of malformed) {
    await initializeTestingMarkets(async (url) =>
      new URL(String(url), 'http://localhost').pathname.endsWith(path)
        ? Response.json(response)
        : fixture(url),
    );
    expect(testingMarketsReady()).toBe(false);
  }
});
