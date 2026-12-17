import { afterEach, expect, test, vi } from 'vitest';
import { fetchRoomDetail, fetchRoomList } from './roomList';
afterEach(() => vi.unstubAllGlobals());
const provider = '01a1f640-bc00-7cf6-bcad-121d5cd73070';
const room = {
  roomId: '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9',
  roomName: 'Synthetic room',
  roomType: 'DOUBLE_BED',
  stockBasis: 'STAY_AVAILABILITY',
  availableQuantity: 2,
  pricePerNight: 50,
  amenities: [],
  images: [],
  discountPolicy: null,
};
test('C5 rejects both stock quantities in a detail', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => Response.json({ ...room, listedQuantity: 9 })),
  );
  expect(
    await fetchRoomDetail(
      '/api/providers/' + provider + '/rooms/' + room.roomId,
      room.roomId,
      new AbortController().signal,
    ),
  ).toEqual({ kind: 'unavailable' });
});
test('C5 rejects duplicate room identities before rendering a list', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () =>
      Response.json({
        providerId: provider,
        providerName: 'Synthetic',
        category: 'HOTEL',
        rooms: [room, { ...room, roomId: room.roomId.toUpperCase() }],
      }),
    ),
  );
  expect(
    await fetchRoomList(
      '/api/providers/' + provider + '/rooms',
      provider,
      new AbortController().signal,
    ),
  ).toEqual({ kind: 'unavailable' });
});

test.each([
  { images: undefined },
  { images: ['not a URI'] },
  { discountPolicy: undefined },
  { discountPolicy: {} },
  {
    discountPolicy: {
      policyId: 'p',
      packageName: 'Premium',
      discountPercentage: 101,
      eligibleMembership: 'PREMIUM',
    },
  },
  {
    discountPolicy: {
      policyId: 'p',
      packageName: 'Premium',
      discountPercentage: 10,
      eligibleMembership: 'STANDARD',
    },
  },
  { branchAddress: null },
  { branchId: 'not an ID' },
])('C5 rejects malformed required or branch metadata: %j', async (change) => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => Response.json({ ...room, ...change })),
  );
  expect(
    await fetchRoomDetail(
      '/api/room',
      room.roomId,
      new AbortController().signal,
    ),
  ).toEqual({ kind: 'unavailable' });
});

test('C5 rejects conflicting addresses for the same branch', async () => {
  const branchId = '01a1f640-bc00-7f6d-ae9a-0c2ace5710e8';
  vi.stubGlobal(
    'fetch',
    vi.fn(async () =>
      Response.json({
        providerId: provider,
        providerName: 'Synthetic',
        category: 'HOTEL',
        rooms: [
          { ...room, branchId, branchAddress: 'Public address A' },
          {
            ...room,
            roomId: branchId,
            branchId: branchId.toUpperCase(),
            branchAddress: 'Public address B',
          },
        ],
      }),
    ),
  );
  expect(
    await fetchRoomList('/api/rooms', provider, new AbortController().signal),
  ).toEqual({ kind: 'unavailable' });
});

test('C5 accepts complete dated and catalogue metadata with withheld address', async () => {
  for (const candidate of [
    room,
    {
      ...room,
      stockBasis: 'CATALOGUE',
      availableQuantity: undefined,
      listedQuantity: 2,
    },
  ]) {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => Response.json(candidate)),
    );
    expect(
      await fetchRoomDetail(
        '/api/room',
        room.roomId,
        new AbortController().signal,
      ),
    ).toMatchObject({ kind: 'detail' });
  }
});

test.each([
  { stockBasis: 'CATALOGUE', listedQuantity: 2 },
  {
    stockBasis: 'CATALOGUE',
    availableQuantity: undefined,
    listedQuantity: 2,
    discountPolicy: {
      policyId: 'p',
      packageName: 'Synthetic',
      discountPercentage: 10,
      eligibleMembership: 'PREMIUM',
    },
  },
])(
  'C5 rejects inconsistent catalogue stock or discounts: %j',
  async (change) => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => Response.json({ ...room, ...change })),
    );
    expect(
      await fetchRoomDetail(
        '/api/room',
        room.roomId,
        new AbortController().signal,
      ),
    ).toEqual({ kind: 'unavailable' });
  },
);

test('C5 accepts a valid local discount and consistently identified branch', async () => {
  const candidate = {
    ...room,
    branchId: provider,
    branchAddress: 'Synthetic public address',
    discountPolicy: {
      policyId: 'p',
      packageName: 'Synthetic Premium',
      discountPercentage: 10,
      eligibleMembership: 'PREMIUM',
    },
  };
  vi.stubGlobal(
    'fetch',
    vi.fn(async () =>
      Response.json({
        providerId: provider,
        providerName: 'Synthetic',
        category: 'HOTEL',
        rooms: [candidate],
      }),
    ),
  );
  expect(
    await fetchRoomList('/api/rooms', provider, new AbortController().signal),
  ).toMatchObject({ kind: 'results', rooms: [candidate] });
});
