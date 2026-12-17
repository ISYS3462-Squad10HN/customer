import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, expect, test, vi } from 'vitest';
import { ProviderRoomsPage, RoomListFeedback } from './ProviderRoomsPage';
import {
  fetchRoomList,
  parseRoomListHref,
  providerRoomsHref,
  roomListApiUrl,
  watchRoomList,
} from './roomList';
import type { Room } from './roomList';

const id = '01a1f640-bc00-7cf6-bcad-121d5cd73070';
const otherId = '01a1f640-bc00-7cf6-bcad-121d5cd73071';
const path = `/providers/${id}/rooms`;
const stay = {
  cityCode: 'JP-TYO',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-15',
  roomQuantity: 2,
  adults: 3,
  children: 0,
};
const apiUrl = `/api${path}?cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=2&adults=3&children=0`;
const criteria = parseRoomListHref(providerRoomsHref(id, stay)!)!.criteria;
const room: Room = {
  roomId: '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9',
  branchId: '01a1f640-bc00-7b4d-8541-4c11297f4950',
  roomName: 'Double Room',
  images: [],
  roomType: 'DOUBLE_BED',
  pricePerNight: 58,
  stockBasis: 'STAY_AVAILABILITY',
  availableQuantity: 4,
  amenities: ['FREE_WIFI'],
  discountPolicy: null,
};

afterEach(() => vi.unstubAllGlobals());

test('a fresh room-list link restores the original provider and all stay details', () => {
  const href = providerRoomsHref(id, stay)!;
  const selection = parseRoomListHref(href);
  expect(selection).toMatchObject({ providerId: id, criteria: stay });
  expect(roomListApiUrl(selection!.providerId, selection!.criteria)).toBe(
    apiUrl,
  );
  const markup = renderToStaticMarkup(
    <ProviderRoomsPage href={href} navigate={vi.fn()} />,
  );
  expect(markup).toContain('12 Jan 2027');
  expect(markup).toContain('15 Jan 2027');
  expect(markup).toContain('3 adults · 2 rooms');
  expect(markup).not.toContain('0 children');
  expect(markup).toContain('Loading rooms');
});

test('a direct link can open with just the provider and market', () => {
  const href = providerRoomsHref(id, {
    cityCode: 'JP-TYO',
    adults: 1,
    children: 1,
  })!;
  const selection = parseRoomListHref(href)!;
  expect(selection.criteria.checkInDate).toBeUndefined();
  expect(roomListApiUrl(id, selection.criteria)).toBe(
    `/api${path}?cityCode=JP-TYO&adults=1&children=1`,
  );
  expect(
    renderToStaticMarkup(<ProviderRoomsPage href={href} navigate={vi.fn()} />),
  ).toContain('1 adult · 1 child');
});

test.each([
  `${path}`,
  `${path}?cityCode=ZZ-ABC`,
  `${path}?cityCode=JP-TYO&cityCode=KR-SEL`,
  `${path}?cityCode=JP-TYO&checkInDate=2027-01-12`,
  `${path}?cityCode=JP-TYO&adults=0`,
  '/providers/%2e%2e%2fsearch/rooms?cityCode=JP-TYO',
])('rejects an invalid provider or stay in %s before lookup', (href) => {
  expect(parseRoomListHref(href)).toBeUndefined();
  expect(
    renderToStaticMarkup(<ProviderRoomsPage href={href} navigate={vi.fn()} />),
  ).toContain('Invalid room list link');
  expect(providerRoomsHref('..', stay)).toBeUndefined();
});

test('passes the allowed lookup query and verifies the provider in the response', async () => {
  const payload = {
    providerId: id,
    providerName: 'Tokyo B Hotel',
    rooms: [room],
  };
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(Response.json(payload))
    .mockResolvedValueOnce(Response.json({ ...payload, providerId: otherId }));
  vi.stubGlobal('fetch', fetch);
  const signal = new AbortController().signal;
  await expect(fetchRoomList(apiUrl, id, signal)).resolves.toEqual({
    kind: 'results',
    providerName: 'Tokyo B Hotel',
    rooms: [room],
  });
  expect(fetch).toHaveBeenCalledWith(apiUrl, {
    signal,
    headers: { Accept: 'application/json' },
  });
  await expect(fetchRoomList(apiUrl, id, signal)).resolves.toEqual({
    kind: 'unavailable',
  });
});

test.each([
  ['mixed stock', [{ ...room, listedQuantity: 4 }]],
  ['duplicate IDs', [room, { ...room }]],
  [
    'conflicting branch addresses',
    [
      { ...room, branchAddress: 'Tokyo 1-1' },
      { ...room, roomId: otherId, branchAddress: 'Tokyo 2-2' },
    ],
  ],
  [
    'partially withheld branch address',
    [room, { ...room, roomId: otherId, branchAddress: 'Tokyo 1-1' }],
  ],
  ['blank branch address', [{ ...room, branchAddress: '  ' }]],
  ['missing branch ID', [{ ...room, branchId: undefined }]],
  ['missing room images', [{ ...room, images: undefined }]],
  ['missing discount policy field', [{ ...room, discountPolicy: undefined }]],
  [
    'invalid discount policy',
    [
      {
        ...room,
        discountPolicy: {
          policyId: 'premium',
          packageName: 'Premium stay',
          discountPercentage: 101,
          eligibleMembership: 'PREMIUM',
        },
      },
    ],
  ],
])('rejects a room page with %s before display', async (_reason, rooms) => {
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValue(
        Response.json({ providerId: id, providerName: 'Tokyo B Hotel', rooms }),
      ),
  );
  await expect(
    fetchRoomList(apiUrl, id, new AbortController().signal),
  ).resolves.toEqual({ kind: 'unavailable' });
});

test.each([
  [400, 'invalid'],
  [404, 'missing'],
  [503, 'unavailable'],
] as const)('keeps the %i HTTP outcome distinct', async (status, kind) => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(new Response(null, { status })),
  );
  await expect(
    fetchRoomList(apiUrl, id, new AbortController().signal),
  ).resolves.toEqual({ kind });
  const markup = renderToStaticMarkup(
    <RoomListFeedback
      state={{ kind }}
      retry={vi.fn()}
      providerId={id}
      criteria={criteria}
    />,
  );
  expect(markup.includes('Retry room list')).toBe(kind === 'unavailable');
});

test('handles unreadable responses as unavailable', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('<html>')));
  await expect(
    fetchRoomList(apiUrl, id, new AbortController().signal),
  ).resolves.toEqual({
    kind: 'unavailable',
  });
});

test('delivers the current lookup and discards a reply after leaving its room list', async () => {
  const response = () =>
    Response.json({
      providerId: id,
      providerName: 'Tokyo B Hotel',
      rooms: [room],
    });
  let replyLate!: (response: Response) => void;
  const late = new Promise<Response>((resolve) => {
    replyLate = resolve;
  });
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(response())
    .mockReturnValueOnce(late);
  vi.stubGlobal('fetch', fetch);

  const observed = vi.fn();
  watchRoomList(apiUrl, id, observed);
  await vi.waitFor(() =>
    expect(observed).toHaveBeenCalledWith(
      expect.objectContaining({ kind: 'results' }),
    ),
  );

  const ignored = vi.fn();
  const stop = watchRoomList(apiUrl, id, ignored);
  const signal = fetch.mock.calls[1]?.[1].signal as AbortSignal;
  stop();
  expect(signal.aborted).toBe(true);
  replyLate(response());
  await new Promise<void>((resolve) => setImmediate(resolve));
  expect(ignored).not.toHaveBeenCalled();
});

test('renders empty, stay availability and catalogue stock separately', () => {
  const render = (
    rooms: Extract<
      Awaited<ReturnType<typeof fetchRoomList>>,
      { kind: 'results' }
    >['rooms'],
  ) =>
    renderToStaticMarkup(
      <RoomListFeedback
        state={{ kind: 'results', providerName: 'Tokyo B Hotel', rooms }}
        providerId={id}
        criteria={criteria}
        retry={vi.fn()}
      />,
    );
  expect(render([])).toContain('No rooms available for this stay.');
  const listed = {
    roomId: room.roomId,
    branchId: room.branchId,
    roomName: room.roomName,
    images: room.images,
    roomType: room.roomType,
    pricePerNight: room.pricePerNight,
    amenities: room.amenities,
    discountPolicy: null,
    stockBasis: 'CATALOGUE',
    listedQuantity: 4,
  } as const;
  const match = render([room]);
  expect(match).toContain('Available for this stay: 4');
  expect(match).toContain('aria-label="View details for Double Room"');
  expect(match).toContain(
    `href="${path}/${room.roomId}?branchId=${room.branchId}&amp;cityCode=JP-TYO&amp;checkInDate=2027-01-12&amp;checkOutDate=2027-01-15&amp;roomQuantity=2&amp;adults=3&amp;children=0"`,
  );
  expect(render([listed])).toContain('Listed rooms: 4');
});
