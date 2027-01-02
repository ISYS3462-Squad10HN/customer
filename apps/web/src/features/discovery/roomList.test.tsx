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
const apiUrl = `/api${path}?cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=2`;
const criteria = parseRoomListHref(providerRoomsHref(id, stay)!)!.criteria;
const room: Room = {
  roomId: '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9',
  images: [],
  discountPolicy: null,
  roomName: 'Double Room',
  roomType: 'DOUBLE_BED',
  pricePerNight: 58,
  stockBasis: 'STAY_AVAILABILITY',
  availableQuantity: 4,
  amenities: ['FREE_WIFI'],
};

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

test('party-ready lists forward only the explicitly entered guest counts', () => {
  vi.stubEnv('VITE_PP_ROOM_PARTY', 'true');
  expect(roomListApiUrl(id, stay)).toBe(apiUrl + '&adults=3&children=0');
  expect(roomListApiUrl(id, { cityCode: 'JP-TYO', adults: 2 })).toBe(
    '/api' + path + '?cityCode=JP-TYO&adults=2',
  );
  expect(roomListApiUrl(id, { ...stay, cityCode: 'VN-HAN' })).toBe(
    '/api' + path + '?cityCode=VN-HAN',
  );
});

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
    `/api${path}?cityCode=JP-TYO`,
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
    category: 'HOTEL',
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
    redirect: 'error',
    headers: { Accept: 'application/json' },
  });
  await expect(fetchRoomList(apiUrl, id, signal)).resolves.toEqual({
    kind: 'unavailable',
  });
});

test('accepts only catalogue stock for an undated room list', async () => {
  const { availableQuantity: listedQuantity, ...metadata } = room;
  const listedRoom = { ...metadata, stockBasis: 'CATALOGUE', listedQuantity };
  const payload = {
    providerId: id,
    category: 'HOTEL',
    providerName: 'Tokyo B Hotel',
  };
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValueOnce(Response.json({ ...payload, rooms: [room] }))
      .mockResolvedValueOnce(
        Response.json({ ...payload, rooms: [listedRoom] }),
      ),
  );
  const url = roomListApiUrl(id, { cityCode: 'JP-TYO' });
  const signal = new AbortController().signal;
  await expect(fetchRoomList(url, id, signal)).resolves.toEqual({
    kind: 'unavailable',
  });
  await expect(fetchRoomList(url, id, signal)).resolves.toEqual({
    kind: 'results',
    providerName: payload.providerName,
    rooms: [listedRoom],
  });
});

const branched = { ...room, branchId: otherId };
const sibling = { ...branched, roomId: id };
const publicAddress = '2-3-1 Asakusa, Tokyo';

test.each([
  [
    'same public address',
    [
      { ...branched, branchAddress: publicAddress },
      { ...sibling, branchAddress: publicAddress },
    ],
    'results',
  ],
  ['same withheld address', [branched, sibling], 'results'],
  [
    'distinct legacy rooms',
    [room, { ...room, roomId: id, branchAddress: publicAddress }],
    'results',
  ],
  [
    'one public and one withheld',
    [{ ...branched, branchAddress: publicAddress }, sibling],
    'unavailable',
  ],
  [
    'one withheld and one public',
    [branched, { ...sibling, branchAddress: publicAddress }],
    'unavailable',
  ],
  ['explicit null', [{ ...room, branchAddress: null }], 'unavailable'],
  ['blank address', [{ ...room, branchAddress: '  ' }], 'unavailable'],
] as const)('validates branch addresses: %s', async (_name, rooms, kind) => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(
      Response.json({
        providerId: id,
        category: 'HOTEL',
        providerName: 'Tokyo B Hotel',
        rooms,
      }),
    ),
  );
  const outcome = await fetchRoomList(apiUrl, id, new AbortController().signal);
  expect(outcome.kind).toBe(kind);
  if (outcome.kind === 'results') expect(outcome.rooms).toEqual(rooms);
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
      category: 'HOTEL',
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
  await Promise.resolve();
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
    ...room,
    stockBasis: 'CATALOGUE',
    listedQuantity: 4,
  } as const;
  const match = render([room]);
  expect(match).toContain('Available for this stay: 4');
  expect(match).toContain('aria-label="View details for Double Room"');
  expect(match).toContain(
    `href="${path}/${room.roomId}?cityCode=JP-TYO&amp;checkInDate=2027-01-12&amp;checkOutDate=2027-01-15&amp;roomQuantity=2&amp;adults=3&amp;children=0"`,
  );
  expect(render([listed])).toContain('Listed rooms: 4');
});

test('repeated room IDs cannot turn into two bookable results', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () =>
      Response.json({
        providerId: id,
        category: 'HOTEL',
        providerName: 'Tokyo B Hotel',
        rooms: [room, { ...room, roomId: room.roomId.toUpperCase() }],
      }),
    ),
  );
  expect(await fetchRoomList(apiUrl, id, new AbortController().signal)).toEqual(
    { kind: 'unavailable' },
  );
});

test.each([
  { category: undefined },
  { category: 'bad' },
  { rooms: [{ ...room, listedQuantity: 3 }] },
  { rooms: [room, { ...room, roomId: otherId, pricePerNight: 12.345 }] },
])('rejects inconsistent list metadata %o', async (bad) => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(
      Response.json({
        providerId: id,
        providerName: 'Tokyo B Hotel',
        category: 'HOTEL',
        rooms: [room],
        ...bad,
      }),
    ),
  );
  expect(
    (await fetchRoomList(apiUrl, id, new AbortController().signal)).kind,
  ).toBe('unavailable');
});
test('the list link keeps submitted filters on reload', () => {
  const href = providerRoomsHref(id, {
    ...stay,
    q: 'A & B',
    categories: ['HOTEL', 'RESORT'],
  })!;
  const parsed = parseRoomListHref(href)!;
  expect(parsed.criteria).toMatchObject({
    q: 'A & B',
    categories: ['HOTEL', 'RESORT'],
  });
  expect(roomListApiUrl(id, parsed.criteria)).toBe(apiUrl);
});
