import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, expect, test, vi } from 'vitest';
import { afterSignIn, signInHref } from '../../app/routes';
import { RoomDetailFeedback, RoomDetailsPage } from './RoomDetailsPage';
import {
  checkoutSelection,
  matchesPreferences,
  fetchRoomDetail,
  fetchRoomList,
  parseRoomDetailHref,
  roomDetailApiUrl,
  roomDetailHref,
  roomCheckoutHref,
  watchRoomSelection,
} from './roomList';
import type { Room, RoomDetailOutcome } from './roomList';

const providerId = '01a1f640-bc00-7cf6-bcad-121d5cd73071';
const roomId = '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9';
const path = `/providers/${providerId}/rooms/${roomId}`;
const stay = {
  cityCode: 'JP-TYO',
  adults: 4,
  children: 1,
  roomQuantity: 3,
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-15',
};
const api = `/api${path}?cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15`;
const room = {
  roomId,
  images: [],
  discountPolicy: null,
  roomName: 'Twin Room',
  roomType: 'SINGLE_TWIN_BED',
  amenities: ['KITCHEN'],
  stockBasis: 'STAY_AVAILABILITY',
  availableQuantity: 3,
  pricePerNight: 25,
} satisfies Room;

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

test('a fresh detail link reconstructs both IDs and the stay without adding guests or quantity to the API query', () => {
  const href = roomDetailHref(providerId, roomId, stay)!;
  const parsed = parseRoomDetailHref(href)!;
  expect(parsed).toMatchObject({ providerId, roomId, criteria: stay });
  expect(
    roomDetailApiUrl(parsed.providerId, parsed.roomId, parsed.criteria),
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

test.each([
  ['JP-TYO', true],
  ['KR-SEL', true],
  ['VN-HAN', false],
])(
  'the branch detail field is scoped to local markets (%s)',
  (cityCode, sendsBranch) => {
    vi.stubEnv('VITE_PP_ROOM_DETAIL_BRANCH', 'true');
    const criteria = { ...stay, cityCode };
    const legacy = sendsBranch
      ? api.replace('JP-TYO', cityCode)
      : `/api${path}?cityCode=${cityCode}`;
    expect(roomDetailApiUrl(providerId, roomId, criteria)).toBe(legacy);
    expect(roomDetailApiUrl(providerId, roomId, criteria, providerId)).toBe(
      sendsBranch ? legacy + '&branchId=' + providerId : legacy,
    );
  },
);

test('a detail link can be opened with the market and neither stay date', () => {
  const href = roomDetailHref(providerId, roomId, { cityCode: 'JP-TYO' })!;
  expect(parseRoomDetailHref(href)?.criteria.checkInDate).toBeUndefined();
  expect(roomDetailApiUrl(providerId, roomId, { cityCode: 'JP-TYO' })).toBe(
    `/api${path}?cityCode=JP-TYO`,
  );
});

test('party-ready detail forwards the selected room, quantity and branch only to local markets', () => {
  vi.stubEnv('VITE_PP_ROOM_PARTY', 'true');
  expect(roomDetailApiUrl(providerId, roomId, stay, providerId)).toBe(
    api + '&roomQuantity=3&adults=4&children=1&branchId=' + providerId,
  );
  expect(
    roomDetailApiUrl(
      providerId,
      roomId,
      { ...stay, cityCode: 'VN-HAN' },
      providerId,
    ),
  ).toBe('/api' + path + '?cityCode=VN-HAN');
});

test('an out-of-scope room refusal remains retryable', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () =>
      Response.json({ code: 'ROOM_UNAVAILABLE' }, { status: 422 }),
    ),
  );
  const signal = new AbortController().signal;
  const list = `/api/providers/${providerId}/rooms?cityCode=JP-TYO&adults=4`;
  const pms = `/api${path}?cityCode=VN-HAN&roomQuantity=3`;
  const branchOnly = api + '&branchId=' + providerId;
  expect((await fetchRoomList(list, providerId, signal)).kind).toBe(
    'unavailable',
  );
  for (const url of [api, pms, branchOnly]) {
    expect((await fetchRoomDetail(url, roomId, signal)).kind).toBe(
      'unavailable',
    );
  }
});

test.each([
  ['ROOM_UNAVAILABLE', 'stayUnavailable'],
  ['UNRELATED', 'unavailable'],
] as const)(
  'only a typed 422 %s becomes an edit-stay outcome',
  async (code, kind) => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => Response.json({ code }, { status: 422 })),
    );
    const result = await fetchRoomDetail(
      api + '&adults=4&children=1&roomQuantity=3',
      roomId,
      new AbortController().signal,
    );
    expect(result.kind).toBe(kind);
    if (result.kind === 'stayUnavailable') {
      const selection = parseRoomDetailHref(
        roomDetailHref(providerId, roomId, stay)!,
      )!;
      const html = renderToStaticMarkup(
        <RoomDetailFeedback
          selection={selection}
          state={result}
          retry={vi.fn()}
        />,
      );
      expect(html).toContain(
        'This room cannot accommodate your selected stay.',
      );
      expect(html).toContain('Edit stay in Search');
      expect(html).toContain('adults=4');
      expect(html).not.toContain('Continue to checkout');
    }
  },
);

test.each([
  path,
  `${path}?cityCode=JP-TYO&checkInDate=2027-01-12`,
  `/providers/${providerId}/rooms/%2e%2e%2frooms?cityCode=JP-TYO`,
])('rejects a malformed detail link %s', (href) => {
  expect(parseRoomDetailHref(href)).toBeUndefined();
  expect(
    renderToStaticMarkup(<RoomDetailsPage href={href} navigate={vi.fn()} />),
  ).toContain('Invalid room link');
  expect(roomDetailHref(providerId, '..', stay)).toBeUndefined();
});

test('correlates the response with the selected room ID', async () => {
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(Response.json(room))
    .mockResolvedValueOnce(Response.json({ ...room, roomId: providerId }))
    .mockResolvedValueOnce(Response.json({ ...room, amenities: ['UNKNOWN'] }));
  vi.stubGlobal('fetch', fetch);
  const signal = new AbortController().signal;
  await expect(fetchRoomDetail(api, roomId, signal)).resolves.toEqual({
    kind: 'detail',
    room,
  });
  expect(fetch).toHaveBeenCalledWith(api, {
    signal,
    redirect: 'error',
    headers: { Accept: 'application/json' },
  });
  await expect(fetchRoomDetail(api, roomId, signal)).resolves.toEqual({
    kind: 'unavailable',
  });
  await expect(fetchRoomDetail(api, roomId, signal)).resolves.toEqual({
    kind: 'unavailable',
  });
});

test('accepts only catalogue stock for an undated room detail', async () => {
  const { availableQuantity: listedQuantity, ...metadata } = room;
  const listedRoom = { ...metadata, stockBasis: 'CATALOGUE', listedQuantity };
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValueOnce(Response.json(room))
      .mockResolvedValueOnce(Response.json(listedRoom)),
  );
  const url = roomDetailApiUrl(providerId, roomId, { cityCode: 'JP-TYO' });
  const signal = new AbortController().signal;
  await expect(fetchRoomDetail(url, roomId, signal)).resolves.toEqual({
    kind: 'unavailable',
  });
  await expect(fetchRoomDetail(url, roomId, signal)).resolves.toEqual({
    kind: 'detail',
    room: listedRoom,
  });
});

test('loads the provider name independently from the exact room and cancels both requests on exit', async () => {
  const provider = {
    providerId,
    category: 'HOTEL',
    providerName: 'Tokyo A Hotel',
    rooms: [],
  };
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(Response.json(room))
    .mockResolvedValueOnce(Response.json(provider))
    .mockResolvedValueOnce(Response.json(room))
    .mockResolvedValueOnce(Response.json({ ...provider, providerId: roomId }));
  vi.stubGlobal('fetch', fetch);
  const selection = parseRoomDetailHref(
    roomDetailHref(providerId, roomId, stay)!,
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
  selection = parseRoomDetailHref(roomDetailHref(providerId, roomId, stay)!)!,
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
      room: { ...room, stockBasis: 'CATALOGUE', listedQuantity: 3 },
    }),
  ).toContain('Choose dates to check availability');
});

test('the room-detail link carries only the selected stay and keeps it through sign-in', () => {
  const parsed = parseRoomDetailHref(
    roomDetailHref(providerId, roomId, stay)!,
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
      roomDetailHref(providerId, roomId, { ...stay, ...invalid })!,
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

test('preferences survive a fresh link and stay out of lookup and checkout', () => {
  const href = roomDetailHref(providerId, roomId, {
    ...stay,
    q: 'Tokyo A',
    categories: ['HOTEL'],
    roomTypes: ['SINGLE_TWIN_BED'],
    amenities: ['KITCHEN'],
  })!;
  const selection = parseRoomDetailHref(href)!;
  expect(selection.criteria).toMatchObject({
    q: 'Tokyo A',
    categories: ['HOTEL'],
  });
  expect(selection.criteria.roomTypes).toEqual(['SINGLE_TWIN_BED']);
  expect(
    matchesPreferences(
      { ...room, stockBasis: 'STAY_AVAILABILITY', availableQuantity: 3 },
      selection.criteria,
    ),
  ).toBe(true);
  expect(
    matchesPreferences(
      { ...room, stockBasis: 'STAY_AVAILABILITY', availableQuantity: 2 },
      selection.criteria,
    ),
  ).toBe(false);
  expect(
    matchesPreferences(
      {
        ...room,
        stockBasis: 'STAY_AVAILABILITY',
        availableQuantity: 3,
        amenities: ['FREE_WIFI'],
      },
      selection.criteria,
    ),
  ).toBe(false);
  expect(roomDetailApiUrl(providerId, roomId, selection.criteria)).toBe(api);
  expect(roomCheckoutHref(selection)).not.toMatch(
    /roomTypes|amenities|categories|q=/,
  );
});

test('default detail requests omit the branch but links retain and validate it', () => {
  vi.stubEnv('VITE_PP_ROOM_DETAIL_BRANCH', '');
  const href = roomDetailHref(providerId, roomId, stay, roomId)!;
  const selection = parseRoomDetailHref(href)!;
  expect(selection.branchId).toBe(roomId);
  const checkoutHref = roomCheckoutHref(selection)!;
  expect(checkoutSelection(checkoutHref)?.branchId).toBe(roomId);
  expect(
    checkoutSelection(checkoutHref + '&branchId=' + roomId),
  ).toBeUndefined();
  expect(
    checkoutSelection(
      checkoutHref.replace('branchId=' + roomId, 'branchId=bad'),
    ),
  ).toBeUndefined();
  expect(
    roomDetailApiUrl(
      providerId,
      roomId,
      selection.criteria,
      selection.branchId,
    ),
  ).not.toContain('branchId');
  expect(parseRoomDetailHref(href + '&branchId=' + roomId)).toBeUndefined();
  expect(
    parseRoomDetailHref(href.replace('branchId=' + roomId, 'branchId=bad')),
  ).toBeUndefined();
  expect(roomDetailHref(providerId, roomId, stay, 'bad')).toBeUndefined();
});

const premium = {
  policyId: 'summer',
  packageName: 'Summer',
  discountPercentage: 15,
  eligibleMembership: 'PREMIUM',
};
test.each([
  { images: undefined },
  { branchAddress: null },
  { branchId: 'invalid' },
  { images: [' https://cdn.roomscanner.local/rooms/test.jpg '] },
  { images: ['rooms/twin.jpg'] },
  { pricePerNight: 12.345 },
  { discountPolicy: undefined },
  { discountPolicy: {} },
  { discountPolicy: { ...premium, discountPercentage: 101 } },
  { discountPolicy: { ...premium, eligibleMembership: 'STANDARD' } },
  { listedQuantity: 1 },
  { providerId: roomId },
  {
    stockBasis: 'CATALOGUE',
    listedQuantity: 1,
    availableQuantity: undefined,
    discountPolicy: premium,
  },
])('rejects an inconsistent room %o', async (bad) => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(Response.json({ ...room, ...bad })),
  );
  expect(
    await fetchRoomDetail(api, roomId, new AbortController().signal),
  ).toEqual({ kind: 'unavailable' });
});
test('accepts a complete dated premium policy and preserves whole cents', async () => {
  const reply = { ...room, pricePerNight: 12.34, discountPolicy: premium };
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(Response.json(reply)));
  expect(
    await fetchRoomDetail(api, roomId, new AbortController().signal),
  ).toEqual({ kind: 'detail', room: reply });
});

test.each([
  { percentage: 12.5, display: '12.5%' },
  { percentage: 100 / 3, display: '33.33%' },
  { percentage: 15, display: '15%' },
  { percentage: 0.004, display: 'less than 0.01%' },
  { percentage: 99.999, display: 'less than 100%' },
  { percentage: 100, display: '100%' },
])(
  'a dated local room displays $display off without repricing the stay',
  async ({ percentage, display }) => {
    const reply = {
      ...room,
      discountPolicy: {
        ...premium,
        packageName: 'Summer escape',
        discountPercentage: percentage,
      },
    };
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(Response.json(reply)));
    const result = await fetchRoomDetail(
      api,
      roomId,
      new AbortController().signal,
    );
    expect(result).toEqual({ kind: 'detail', room: reply });
    const text = render(result).replace(/<[^>]+>/g, '');
    expect(text).toContain(
      `Premium offer: ${display} off for eligible members`,
    );
    expect(text).toContain('Summer escape');
    expect(text).toContain(
      'The quote confirms eligibility and the final price.',
    );
    expect(text).toMatch(/USD\s+25.00/);
    expect(text).toMatch(/Est. USD\s+225.00/);
  },
);

test('no offer is promised for absent policy, insufficient stock or a shared catalogue room', () => {
  const local = {
    ...room,
    discountPolicy: { ...premium, eligibleMembership: 'PREMIUM' as const },
  };
  const shared = parseRoomDetailHref(
    roomDetailHref(providerId, roomId, { ...stay, cityCode: 'VN-HAN' })!,
  )!;
  for (const markup of [
    render({ kind: 'detail', room }),
    render({ kind: 'detail', room: { ...local, availableQuantity: 1 } }),
    render({ kind: 'detail', room: local }, shared),
    render({
      kind: 'detail',
      room: { ...room, stockBasis: 'CATALOGUE', listedQuantity: 3 },
    }),
  ])
    expect(markup).not.toContain('Premium offer:');
});
