import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, expect, test, vi } from 'vitest';
import { afterSignIn, signInHref } from '../../app/routes';
import { RoomDetailFeedback, RoomDetailsPage } from './RoomDetailsPage';
import {
  fetchRoomDetail,
  parseRoomDetailHref,
  roomDetailApiUrl,
  roomDetailHref,
  roomCheckoutHref,
  watchRoomSelection,
} from './roomList';
import type { Room, RoomDetailOutcome } from './roomList';

const providerId = '01a1f640-bc00-7cf6-bcad-121d5cd73071';
const roomId = '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9';
const branchId = '01a1f640-bc00-7b4d-8541-4c11297f4950';
const path = `/providers/${providerId}/rooms/${roomId}`;
const stay = {
  cityCode: 'JP-TYO',
  adults: 4,
  children: 1,
  roomQuantity: 3,
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-15',
};
const api = `/api${path}?branchId=${branchId}&cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=3&adults=4&children=1`;
const room = {
  roomId,
  branchId,
  roomName: 'Twin Room',
  images: [],
  roomType: 'SINGLE_TWIN_BED',
  amenities: ['KITCHEN'],
  stockBasis: 'STAY_AVAILABILITY',
  availableQuantity: 3,
  pricePerNight: 25,
  discountPolicy: null,
} satisfies Room;

afterEach(() => vi.unstubAllGlobals());

test('a fresh detail link reconstructs both IDs and the full party for the API query', () => {
  const href = roomDetailHref(providerId, roomId, branchId, stay)!;
  const parsed = parseRoomDetailHref(href)!;
  expect(parsed).toMatchObject({
    providerId,
    roomId,
    branchId,
    criteria: stay,
  });
  expect(
    roomDetailApiUrl(
      parsed.providerId,
      parsed.roomId,
      parsed.branchId,
      parsed.criteria,
    ),
  ).toBe(api);
  const markup = renderToStaticMarkup(
    <RoomDetailsPage href={href} navigate={vi.fn()} />,
  );
  expect(markup).toContain('Loading room details');
  expect(markup).toContain('4 adults · 1 child · 3 rooms');
  expect(markup).toContain('12 Jan 2027');
  expect(markup).toContain('15 Jan 2027');
  expect(markup).toContain(
    `href="/providers/${providerId}/rooms?cityCode=JP-TYO&amp;checkInDate=2027-01-12&amp;checkOutDate=2027-01-15&amp;roomQuantity=3&amp;adults=4&amp;children=1"`,
  );
});

test('a detail link can be opened with the market and neither stay date', () => {
  const href = roomDetailHref(providerId, roomId, branchId, {
    cityCode: 'JP-TYO',
  })!;
  expect(parseRoomDetailHref(href)?.criteria.checkInDate).toBeUndefined();
  expect(
    roomDetailApiUrl(providerId, roomId, branchId, { cityCode: 'JP-TYO' }),
  ).toBe(`/api${path}?branchId=${branchId}&cityCode=JP-TYO`);
});

test('legacy detail links without a branch keep their market-scoped lookup', async () => {
  const href = `${path}?cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15`;
  const selection = parseRoomDetailHref(href)!;
  expect(selection.branchId).toBeUndefined();
  expect(
    roomDetailApiUrl(
      selection.providerId,
      selection.roomId,
      selection.branchId,
      selection.criteria,
    ),
  ).toBe(
    `/api${path}?cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15`,
  );
  const fetch = vi.fn().mockResolvedValue(Response.json(room));
  vi.stubGlobal('fetch', fetch);
  await expect(
    fetchRoomDetail(
      '/api/room',
      roomId,
      undefined,
      new AbortController().signal,
    ),
  ).resolves.toEqual({ kind: 'detail', room });
});

test.each([
  path,
  `${path}?cityCode=JP-TYO&checkInDate=2027-01-12`,
  `${path}?cityCode=JP-TYO&branchId=invalid`,
  `${path}?cityCode=JP-TYO&branchId=${branchId}&branchId=${branchId}`,
  `/providers/${providerId}/rooms/%2e%2e%2frooms?cityCode=JP-TYO`,
])('rejects a malformed detail link %s', (href) => {
  expect(parseRoomDetailHref(href)).toBeUndefined();
  expect(
    renderToStaticMarkup(<RoomDetailsPage href={href} navigate={vi.fn()} />),
  ).toContain('Invalid room link');
  expect(roomDetailHref(providerId, '..', branchId, stay)).toBeUndefined();
});

test('correlates the response with the selected room ID', async () => {
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(Response.json(room))
    .mockResolvedValueOnce(Response.json({ ...room, roomId: providerId }))
    .mockResolvedValueOnce(Response.json({ ...room, amenities: ['UNKNOWN'] }))
    .mockResolvedValueOnce(
      Response.json({
        ...room,
        branchId: '01a1f640-bc00-7b4d-8541-4c11297f4951',
      }),
    );
  vi.stubGlobal('fetch', fetch);
  const signal = new AbortController().signal;
  await expect(fetchRoomDetail(api, roomId, branchId, signal)).resolves.toEqual(
    {
      kind: 'detail',
      room,
    },
  );
  expect(fetch).toHaveBeenCalledWith(api, {
    signal,
    headers: { Accept: 'application/json' },
  });
  await expect(fetchRoomDetail(api, roomId, branchId, signal)).resolves.toEqual(
    {
      kind: 'unavailable',
    },
  );
  await expect(fetchRoomDetail(api, roomId, branchId, signal)).resolves.toEqual(
    {
      kind: 'unavailable',
    },
  );
  await expect(fetchRoomDetail(api, roomId, branchId, signal)).resolves.toEqual(
    {
      kind: 'unavailable',
    },
  );
});

test('loads the provider name independently from the exact room and cancels both requests on exit', async () => {
  const provider = { providerId, providerName: 'Tokyo A Hotel', rooms: [] };
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(Response.json(room))
    .mockResolvedValueOnce(Response.json(provider))
    .mockResolvedValueOnce(Response.json(room))
    .mockResolvedValueOnce(Response.json({ ...provider, providerId: roomId }));
  vi.stubGlobal('fetch', fetch);
  const selection = parseRoomDetailHref(
    roomDetailHref(providerId, roomId, branchId, stay)!,
  )!;
  const detail = vi.fn();
  const name = vi.fn();
  const stop = watchRoomSelection(selection, detail, name);
  await vi.waitFor(() => {
    expect(detail).toHaveBeenCalledWith({ kind: 'detail', room });
    expect(name).toHaveBeenCalledWith('Tokyo A Hotel');
  });
  expect(fetch.mock.calls.map(([url]) => url)).toEqual([
    api,
    `/api/providers/${providerId}/rooms?cityCode=JP-TYO`,
  ]);
  stop();
  expect(fetch.mock.calls.map(([, request]) => request.signal.aborted)).toEqual(
    [true, true],
  );

  const otherName = vi.fn();
  const otherDetail = vi.fn();
  watchRoomSelection(selection, otherDetail, otherName);
  await vi.waitFor(() =>
    expect(otherDetail).toHaveBeenCalledWith({ kind: 'detail', room }),
  );
  expect(otherName).not.toHaveBeenCalled();
});

function render(
  state: RoomDetailOutcome,
  selection = parseRoomDetailHref(
    roomDetailHref(providerId, roomId, branchId, stay)!,
  )!,
) {
  return renderToStaticMarkup(
    <RoomDetailFeedback state={state} selection={selection} retry={vi.fn()} />,
  );
}

test.each([
  [400, 'invalid', 'Check the room link'],
  [404, 'missing', 'could not be found'],
  [503, 'unavailable', 'Retry room details'],
] as const)(
  'displays a distinct detail outcome for HTTP %i',
  async (status, kind, text) => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(new Response(null, { status })),
    );
    const outcome = await fetchRoomDetail(
      api,
      roomId,
      branchId,
      new AbortController().signal,
    );
    expect(outcome).toEqual({ kind });
    expect(render(outcome)).toContain(text);
  },
);

test('shows current stock, stale availability and catalogue stock distinctly', () => {
  const available = render({ kind: 'detail', room });
  expect(available).toContain('Available for this stay: 3');
  expect(available).toContain('Kitchen');
  expect(
    render({ kind: 'detail', room: { ...room, availableQuantity: 2 } }),
  ).toContain('Only 2 available for the 3 rooms requested.');
  expect(
    render({ kind: 'detail', room: { ...room, availableQuantity: 0 } }),
  ).toContain('no longer available for your stay');
  expect(
    render({
      kind: 'detail',
      room: {
        roomId: room.roomId,
        branchId: room.branchId,
        roomName: room.roomName,
        images: room.images,
        roomType: room.roomType,
        amenities: room.amenities,
        stockBasis: 'CATALOGUE',
        listedQuantity: 3,
        pricePerNight: room.pricePerNight,
        discountPolicy: null,
      },
    }),
  ).toContain('Choose dates to check availability');
});

test('the room-detail link carries only the selected stay and keeps it through sign-in', () => {
  const parsed = parseRoomDetailHref(
    roomDetailHref(providerId, roomId, branchId, stay)!,
  )!;
  const href = roomCheckoutHref(parsed)!;
  const url = new URL(href, 'https://roomscanner.invalid');
  expect(url.pathname).toBe('/checkout');
  expect(Object.fromEntries(url.searchParams)).toEqual({
    providerId,
    roomId,
    cityCode: stay.cityCode,
    checkInDate: stay.checkInDate,
    checkOutDate: stay.checkOutDate,
    roomQuantity: '3',
    adults: '4',
    children: '1',
  });
  expect(render({ kind: 'detail', room })).toContain(
    `href="${href.replaceAll('&', '&amp;')}"`,
  );
  expect(
    afterSignIn(signInHref(href), {
      status: 'signed-in',
      admin: false,
      premium: false,
    }),
  ).toBe(href);
});

test.each([
  { checkInDate: undefined, checkOutDate: undefined },
  { adults: undefined },
  { children: undefined },
  { roomQuantity: undefined },
  { roomQuantity: 6 },
])(
  'offers Search to complete or correct the stay before checkout',
  (invalid) => {
    const parsed = parseRoomDetailHref(
      roomDetailHref(providerId, roomId, branchId, { ...stay, ...invalid })!,
    )!;
    const markup = render(
      { kind: 'detail', room: { ...room, availableQuantity: 6 } },
      parsed,
    );
    expect(markup).toContain('Complete stay details in Search');
    expect(markup).not.toContain('Continue to checkout');
  },
);

test('an unavailable room cannot start checkout from its detail page', () => {
  expect(
    render({ kind: 'detail', room: { ...room, availableQuantity: 0 } }),
  ).not.toContain('Continue to checkout');
  expect(
    render({ kind: 'detail', room: { ...room, availableQuantity: 2 } }),
  ).not.toContain('Continue to checkout');
  expect(render({ kind: 'unavailable' })).not.toContain('Continue to checkout');
});
