// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { StayDates, suggestedNight } from './StayDates';
import { RoomGallery, roomPhotos } from './RoomGallery';
import { RoomDetailsPage } from './RoomDetailsPage';
import { ProviderRoomsPage } from './ProviderRoomsPage';
import type { Room } from './roomList';

const providerId = '01a1f640-bc00-7cf6-bcad-121d5cd73071';
const roomId = '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9';
const path = '/providers/' + providerId + '/rooms';
const room: Room = {
  roomId,
  images: [],
  discountPolicy: null,
  roomName: 'Twin Room',
  roomType: 'SINGLE_TWIN_BED',
  pricePerNight: 25,
  amenities: ['KITCHEN'],
  stockBasis: 'CATALOGUE',
  listedQuantity: 3,
};
const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  document.body.append(host);
  root = createRoot(host);
  history.replaceState(null, '', '/');
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  vi.useRealTimers();
});

test('the next night follows the destination calendar through midnight and leap day', () => {
  expect(suggestedNight(new Date('2026-12-30T15:01:00Z'))).toEqual({
    today: '2026-12-31',
    arrival: '2027-01-01',
    departure: '2027-01-02',
  });
  expect(suggestedNight(new Date('2028-02-28T12:00:00Z')).arrival).toBe(
    '2028-02-29',
  );
});

test.each([undefined, roomId])(
  'only confirming dates navigates to the selected listing %s',
  async (id) => {
    vi.setSystemTime(new Date('2026-12-12T03:00:00Z'));
    await act(() =>
      root.render(
        <StayDates
          stay={{ cityCode: 'JP-TYO', adults: 3 }}
          providerId={providerId}
          roomId={id}
          name="Tokyo A Hotel"
        />,
      ),
    );
    const dialog = host.querySelector('dialog')!;
    dialog.showModal = () => {
      dialog.open = true;
    };
    dialog.close = () => {
      dialog.open = false;
    };
    const trigger = host.querySelector('button')!;
    await act(() => trigger.click());
    expect(dialog.textContent).toContain('13 Dec 2026');
    expect(dialog.textContent).toContain('14 Dec 2026');
    expect(location.pathname).toBe('/');
    await act(() => dialog.querySelector('button')!.click());
    expect(dialog.open).toBe(false);
    await act(() => trigger.click());
    const pick = async (selector: string) =>
      act(() => dialog.querySelector<HTMLButtonElement>(selector)!.click());
    await pick('[aria-label="Next month"]');
    await pick('[data-date="2027-01-12"]');
    await pick('[data-date="2027-01-15"]');
    await pick('.range-bottom .rs-button');
    expect(location.pathname).toBe(id ? path + '/' + id : path);
    expect(Object.fromEntries(new URLSearchParams(location.search))).toEqual({
      cityCode: 'JP-TYO',
      adults: '3',
      children: '0',
      roomQuantity: '1',
      checkInDate: '2027-01-12',
      checkOutDate: '2027-01-15',
    });
  },
);

test('fixture gallery wraps and recovers from missing files', async () => {
  vi.stubEnv('DISCOVERY_FIXTURES', 'true');
  const images = [
    'https://cdn.roomscanner.local/rooms/a.webp',
    'https://cdn.roomscanner.local/rooms/b.webp',
    'https://example.org/other.webp',
  ];
  await act(() =>
    root.render(<RoomGallery room={{ ...room, images }} cityCode="JP-TYO" />),
  );
  const photo = () => host.querySelector('img')!;
  const buttons = host.querySelectorAll('button');
  await act(() => buttons[0]!.click());
  expect(photo().src).toBe(images[1]);
  await act(() => buttons[1]!.click());
  expect(photo().src).toBe(images[0]);
  for (let i = 0; i < 2; i++)
    await act(() => {
      photo().dispatchEvent(new Event('error'));
    });
  expect(host.textContent).toContain('Photo unavailable');
  expect(host.querySelector('.room-photo-unavailable')).not.toBeNull();
  expect(host.querySelector('.room-gallery')).toBeNull();
  expect(host.querySelector('button')).toBeNull();
});

const localMedia = {
  origin: 'https://local-provider.example',
  pathPrefix: '/api/catalogue-media/',
};

test.each(['JP-TYO', 'KR-SEL'])(
  'local gallery uses only its configured scope for %s',
  (cityCode) => {
    vi.stubEnv('VITE_LOCAL_ROOM_MEDIA_SCOPE', JSON.stringify(localMedia));
    vi.stubEnv(
      'VITE_PMS_ROOM_MEDIA_ORIGINS',
      JSON.stringify({
        'SQUAD-9': {
          origin: 'https://shared.example',
          pathPrefix: '/catalogue/',
        },
      }),
    );
    const cover =
      localMedia.origin +
      localMedia.pathPrefix +
      cityCode.slice(0, 2) +
      '/cover.webp';
    const second = cover.replace('cover', 'detail');
    const shared = 'https://shared.example/catalogue/shared.webp';
    const listing = {
      ...room,
      images: [cover, shared, localMedia.origin + '/rooms/photo.webp', second],
    };
    expect(roomPhotos(listing, cityCode)).toEqual([cover, second]);
    expect(roomPhotos(listing, 'VN-HAN')).toEqual([shared]);
    expect(roomPhotos(listing, 'JP-XXX')).toEqual([]);
    expect(roomPhotos(listing, '')).toEqual([]);
  },
);

test.each([
  undefined,
  '',
  'broken',
  '{}',
  '{"origin":"https://local-provider.example"}',
  '{"origin":"http://local-provider.example","pathPrefix":"/api/catalogue-media/"}',
])(
  'an absent or invalid local scope leaves real and fixture URLs off (%s)',
  (setting) => {
    vi.stubEnv('VITE_LOCAL_ROOM_MEDIA_SCOPE', setting);
    expect(
      roomPhotos(
        {
          ...room,
          images: [
            'https://local-provider.example/api/catalogue-media/JP/cover.webp',
            'https://cdn.roomscanner.local/rooms/a.webp',
          ],
        },
        'JP-TYO',
      ),
    ).toEqual([]);
  },
);

test('local room list and cold detail preserve cover identity and gallery order', async () => {
  vi.stubEnv('VITE_LOCAL_ROOM_MEDIA_SCOPE', JSON.stringify(localMedia));
  const first = localMedia.origin + localMedia.pathPrefix + 'JP/first.webp';
  const second = localMedia.origin + localMedia.pathPrefix + 'JP/second.webp';
  const listing = { ...room, images: [first, second] };
  const list = {
    providerId,
    category: 'HOTEL',
    providerName: 'Local fixture hotel',
    rooms: [listing],
  };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) =>
      Response.json(url.includes(roomId) ? listing : list),
    ),
  );
  const navigate = vi.fn();
  await act(() =>
    root.render(
      <ProviderRoomsPage
        navigate={navigate}
        href={path + '?cityCode=JP-TYO'}
      />,
    ),
  );
  const photo = () => host.querySelector<HTMLImageElement>('.room-photo img');
  expect(photo()?.src).toBe(first);
  await act(() => photo()!.dispatchEvent(new Event('error')));
  expect(photo()).toBeNull();
  expect(host.textContent).toContain('Photo unavailable');
  const href = host
    .querySelector<HTMLAnchorElement>('.room-rate a')!
    .getAttribute('href')!;
  expect(href).toBe(path + '/' + roomId + '?cityCode=JP-TYO');
  await act(() => root.unmount());
  root = createRoot(host);
  await act(() =>
    root.render(<RoomDetailsPage navigate={navigate} href={href} />),
  );
  expect(photo()?.src).toBe(first);
  await act(() => photo()!.dispatchEvent(new Event('error')));
  expect(photo()?.src).toBe(second);
});

test('the shared room cover keeps its place when that photo fails', async () => {
  vi.stubEnv(
    'VITE_PMS_ROOM_MEDIA_ORIGINS',
    JSON.stringify({
      'SQUAD-9': {
        origin: 'https://media.squad9.example',
        pathPrefix: '/catalogue/',
      },
      'SQUAD-4': {
        origin: 'https://media.squad4.example',
        pathPrefix: '/catalogue/',
      },
    }),
  );
  const images = [
    'https://media.squad9.example/catalogue/cover.webp',
    'https://media.squad4.example/catalogue/wrong-owner.webp',
    'https://media.squad9.example/catalogue/detail.webp',
    'https://media.squad9.example/other/other-room.webp',
  ];
  await act(() =>
    root.render(
      <RoomGallery room={{ ...room, images }} cityCode="VN-HAN" thumbnail />,
    ),
  );
  const photo = host.querySelector('img')!;
  expect(photo.src).toBe(images[0]);
  await act(() => photo.dispatchEvent(new Event('error')));
  expect(host.querySelector('img')).toBeNull();
  expect(host.textContent).toContain('Photo unavailable');

  await act(() =>
    root.render(
      <RoomGallery key="detail" room={{ ...room, images }} cityCode="VN-HAN" />,
    ),
  );
  expect(host.querySelector('img')?.src).toBe(images[0]);
  await act(() =>
    host.querySelector<HTMLButtonElement>('[aria-label="Next photo"]')!.click(),
  );
  expect(host.querySelector('img')?.src).toBe(images[2]);
});

test('shared room details require a configured HTTPS origin for that owner', async () => {
  vi.stubEnv(
    'VITE_PMS_ROOM_MEDIA_ORIGINS',
    '{"SQUAD-9":{"origin":"http://media.squad9.example","pathPrefix":"/catalogue/"}}',
  );
  const images = ['https://media.squad9.example/catalogue/cover.webp'];
  await act(() =>
    root.render(<RoomGallery room={{ ...room, images }} cityCode="VN-HAN" />),
  );
  expect(host.querySelector('img')).toBeNull();
  expect(host.textContent).toContain('Photo unavailable');
});

test('shared room gallery keeps only the approved owner path in original order', () => {
  vi.stubEnv(
    'VITE_PMS_ROOM_MEDIA_ORIGINS',
    JSON.stringify({
      'SQUAD-9': {
        origin: 'https://media.squad9.example',
        pathPrefix: '/catalogue/',
      },
    }),
  );
  const cover = 'https://media.squad9.example/catalogue/cover.webp';
  const second = 'https://media.squad9.example/catalogue/room/detail.webp';
  const images = [
    cover,
    'https://media.squad9.example/other/photo.webp',
    'https://media.squad9.example/catalogue-public/photo.webp',
    second,
  ];
  expect(roomPhotos({ ...room, images }, 'VN-HAN')).toEqual([cover, second]);
});

test.each([
  '',
  '{}',
  '{"SQUAD-9":"https://media.squad9.example"}',
  '{"SQUAD-9":{"origin":"https://media.squad9.example"}}',
  '{"SQUAD-9":{"origin":"https://media.squad9.example","pathPrefix":"/catalogue"}}',
])(
  'shared room media fails closed without an approved scope (%s)',
  (config) => {
    vi.stubEnv('VITE_PMS_ROOM_MEDIA_ORIGINS', config);
    const images = ['https://media.squad9.example/catalogue/cover.webp'];
    expect(roomPhotos({ ...room, images }, 'VN-HAN')).toEqual([]);
  },
);

test('the enlarged viewer shares its selected photo with the fixture gallery', async () => {
  vi.stubEnv('DISCOVERY_FIXTURES', 'true');
  const images = [
    'https://cdn.roomscanner.local/rooms/a.webp',
    'https://cdn.roomscanner.local/rooms/b.webp',
  ];
  await act(() =>
    root.render(<RoomGallery room={{ ...room, images }} cityCode="JP-TYO" />),
  );
  const viewer = host.querySelector('dialog')!;
  viewer.showModal = () => {
    viewer.open = true;
  };
  viewer.close = () => {
    viewer.open = false;
  };
  await act(() =>
    host.querySelector<HTMLButtonElement>('.room-expand')!.click(),
  );
  expect(viewer.open).toBe(true);
  for (const key of ['ArrowRight', 'ArrowLeft']) {
    await act(() => {
      viewer.dispatchEvent(
        new KeyboardEvent('keydown', { key, bubbles: true }),
      );
    });
    expect(viewer.querySelector('img')?.src).toBe(
      images[key === 'ArrowRight' ? 1 : 0],
    );
  }
  await act(() => viewer.querySelectorAll('button')[1]!.click());
  expect(viewer.querySelector('img')?.src).toBe(images[1]);
  await act(() => viewer.querySelectorAll('button')[2]!.click());
  expect(host.querySelector('.room-photo img')?.getAttribute('src')).toBe(
    images[0],
  );
  await act(() => viewer.querySelector('button')!.click());
  expect(viewer.open).toBe(false);
});

test('catalogue browsing preserves the room and never exposes checkout without dates', async () => {
  const list = {
    providerId,
    category: 'HOTEL',
    providerName: 'Tokyo A Hotel',
    rooms: [room],
  };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) =>
      Response.json(url.includes(roomId) ? room : list),
    ),
  );
  const props = { navigate: vi.fn(), href: path + '?cityCode=JP-TYO' };
  await act(() => root.render(<ProviderRoomsPage {...props} />));
  expect(host.textContent).toContain('Choose dates');
  const href = host
    .querySelector<HTMLAnchorElement>('.room-rate a')!
    .getAttribute('href')!;
  expect(href).toBe(path + '/' + roomId + '?cityCode=JP-TYO');
  await act(() => root.render(<RoomDetailsPage {...props} href={href} />));
  expect(host.textContent).toContain('Tokyo A Hotel');
  expect(host.textContent).toContain('Listed rooms: 3');
  expect(host.querySelector('a[href^="/checkout"]')).toBeNull();
});

test('a matching room leads the list and other stays exclude the current hotel and duplicates', async () => {
  const other = {
    ...room,
    roomId: '8066289a-0909-3279-accb-2793d187e541',
    roomName: 'Double',
    roomType: 'DOUBLE_BED',
  };
  const list = {
    providerId,
    providerName: 'Tokyo A Hotel',
    category: 'HOTEL',
    rooms: [other, room],
  };
  const provider = {
    providerId,
    providerName: 'Tokyo A Hotel',
    city: 'Tokyo',
    country: 'JP',
    cityCode: 'JP-TYO',
    offeredRoomTypes: ['DOUBLE_BED'],
    category: 'HOTEL',
    totalAvailableRooms: 3,
    startingPricePerNight: 25,
    stockBasis: 'STAY_AVAILABILITY',
  };
  const alternative = {
    ...provider,
    providerId: other.roomId,
    providerName: 'Tokyo B Hotel',
  };
  const results = {
    items: [provider, alternative, alternative],
    nextCursor: null,
    hasMore: false,
  };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) =>
      Response.json(
        url.includes('/search?') ? results : url.includes(roomId) ? room : list,
      ),
    ),
  );
  const props = {
    navigate: vi.fn(),
    href: path + '?cityCode=JP-TYO&roomTypes=SINGLE_TWIN_BED&amenities=KITCHEN',
  };
  await act(() => root.render(<ProviderRoomsPage {...props} />));
  expect(host.querySelector('.room-option')?.textContent).toContain(
    'Twin Room',
  );
  expect(host.querySelectorAll('.room-match')).toHaveLength(1);
  const href = host.querySelector('.room-rate a')!.getAttribute('href')!;
  expect(href).toContain('roomTypes=SINGLE_TWIN_BED');
  await act(() => root.render(<RoomDetailsPage {...props} href={href} />));
  expect(host.querySelector('.room-booking .room-match')).toBeTruthy();
  expect(host.querySelectorAll('.more-stays h3')).toHaveLength(1);
  expect(host.querySelector('.more-stays h3')?.textContent).toBe(
    'Tokyo B Hotel',
  );
  expect(
    host.querySelector('.more-stays div a')?.getAttribute('href'),
  ).toContain('amenities=KITCHEN');
});

test.each([path, path + '/' + roomId])(
  'a stale link %s requests new dates before looking up the stay',
  async (base) => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-12-15T03:00:00Z'));
    const request = vi.fn();
    vi.stubGlobal('fetch', request);
    const Page = base === path ? ProviderRoomsPage : RoomDetailsPage;
    await act(() =>
      root.render(
        <Page
          navigate={vi.fn()}
          href={
            base +
            '?cityCode=JP-TYO&checkInDate=2026-12-14&checkOutDate=2026-12-19'
          }
        />,
      ),
    );
    expect(host.textContent).toContain('check-in date has passed');
    expect(host.querySelector('.date-action')).toBeTruthy();
    expect(host.querySelector('a[href^="/checkout"]')).toBeNull();
    expect(request).not.toHaveBeenCalled();
  },
);

test.each([path, path + '/' + roomId])(
  'a three-room link without an adult count loads the original selection at %s',
  async (base) => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2027-01-01T00:00:00Z'));
    const datedRoom = {
      ...room,
      stockBasis: 'STAY_AVAILABILITY',
      availableQuantity: 3,
      listedQuantity: undefined,
    };
    const request = mockBranch(datedRoom, [datedRoom]);
    const Page = base === path ? ProviderRoomsPage : RoomDetailsPage;
    const dates =
      '?cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-02-11';
    const stay = dates + '&roomQuantity=3';
    await act(() =>
      root.render(<Page href={base + stay} navigate={vi.fn()} />),
    );
    expect(host.textContent).not.toContain('Update your stay');
    expect(host.textContent).toContain(room.roomName);
    expect(
      request.mock.calls
        .map(([url]) => url)
        .filter((url) => url.startsWith('/api' + base + '?')),
    ).toEqual(['/api' + base + (base === path ? stay : dates)]);
  },
);

test.each([path, path + '/' + roomId])(
  'offers a correction before requesting an invalid stay at %s',
  async (base) => {
    vi.setSystemTime(new Date('2027-01-01T00:00:00Z'));
    const request = vi.fn();
    vi.stubGlobal('fetch', request);
    const Page = base === path ? ProviderRoomsPage : RoomDetailsPage;
    const url =
      base + '?cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-02-12';
    await act(() => root.render(<Page href={url} navigate={vi.fn()} />));
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(
      '30 nights or fewer',
    );
    expect(host.querySelector('.date-action')).toBeTruthy();

    await act(() =>
      root.render(
        <Page
          href={
            url.replace('02-12', '02-11') +
            '&roomQuantity=3&adults=1&children=1'
          }
          navigate={vi.fn()}
        />,
      ),
    );
    expect(host.textContent).toContain('Choose at least one guest per room');
    const edit = host
      .querySelector('a[href^="/search?"]')
      ?.getAttribute('href');
    expect(edit).toContain('roomQuantity=3');
    expect(edit).toContain('checkOutDate=2027-02-11');
    expect(request).not.toHaveBeenCalled();
  },
);

const branchId = 'bb359bc6-5f74-5e44-9d76-e492179bc29e';
const branchAddress = '1-2-8 Asakusa, Taito, Tokyo, Japan';
const atBranch = { ...room, branchId, branchAddress };
const branchLink =
  path + '/' + roomId + '?cityCode=JP-TYO&branchId=' + branchId;
function mockBranch(detail: unknown, rooms: unknown[] = [atBranch]) {
  const request = vi.fn(async (url: string) =>
    Response.json(
      url.includes(roomId)
        ? detail
        : url.includes('/search?')
          ? { items: [], hasMore: false, nextCursor: null }
          : {
              providerId,
              category: 'HOTEL',
              providerName: 'Tokyo Akasaka Hotel',
              rooms,
            },
    ),
  );
  vi.stubGlobal('fetch', request);
  return request;
}
test('the enabled detail lookup sends the selected branch from a room list link', async () => {
  vi.stubEnv('VITE_PP_ROOM_DETAIL_BRANCH', 'true');
  const second = {
    ...atBranch,
    branchId: providerId,
    branchAddress: 'Other address',
    roomType: 'DOUBLE_BED',
    roomId: providerId,
  };
  const request = mockBranch(atBranch, [
    second,
    atBranch,
    { ...second, roomId: branchId },
  ]);
  await act(() =>
    root.render(
      <ProviderRoomsPage
        navigate={vi.fn()}
        href={path + '?cityCode=JP-TYO&roomTypes=SINGLE_TWIN_BED'}
      />,
    ),
  );
  expect(host.querySelectorAll('.branch-title')).toHaveLength(2);
  expect(host.querySelector('.branch-title')?.textContent).toContain(
    branchAddress,
  );
  const href = host.querySelector('.room-rate a')!.getAttribute('href')!;
  expect(href).toContain('branchId=' + branchId);
  await act(() =>
    root.render(<RoomDetailsPage navigate={vi.fn()} href={href} />),
  );
  expect(host.querySelector('.street-address')?.textContent).toBe(
    branchAddress,
  );
  expect(host.querySelector('.room-match')).toBeTruthy();
  expect(
    request.mock.calls
      .map(([url]) => url)
      .filter((url) => url.startsWith('/api' + path)),
  ).toEqual([
    '/api' + path + '?cityCode=JP-TYO',
    '/api' + branchLink,
    '/api' + path + '?cityCode=JP-TYO',
  ]);
});
test.each([
  ['', undefined],
  ['', providerId],
  ['true', undefined],
  ['true', providerId],
])(
  'a saved branch link still rejects a mismatched reply (flag %s, branch %s)',
  async (flag, id) => {
    vi.stubEnv('VITE_PP_ROOM_DETAIL_BRANCH', flag);
    const request = mockBranch({
      ...atBranch,
      listedQuantity: undefined,
      branchId: id,
      stockBasis: 'STAY_AVAILABILITY',
      availableQuantity: 4,
    });
    await act(() =>
      root.render(
        <RoomDetailsPage
          navigate={vi.fn()}
          href={
            branchLink +
            '&checkInDate=2099-01-12&checkOutDate=2099-01-14&adults=2&children=0&roomQuantity=1'
          }
        />,
      ),
    );
    expect(host.textContent).toContain('no longer matches');
    expect(host.querySelector('a[href^="/checkout"],.branch-map')).toBeNull();
    const called = request.mock.calls.map(([url]) => url);
    const detail = called.filter((url) => url.startsWith('/api' + path + '/'));
    expect(detail).toHaveLength(1);
    if (flag === 'true') expect(detail[0]).toContain('branchId=' + branchId);
    else expect(detail[0]).not.toContain('branchId');
  },
);
test('a scoped 404 does not retry unscoped or offer checkout', async () => {
  vi.stubEnv('VITE_PP_ROOM_DETAIL_BRANCH', 'true');
  const request = mockBranch(atBranch);
  request.mockImplementationOnce(
    async () => new Response(null, { status: 404 }),
  );
  await act(() =>
    root.render(
      <RoomDetailsPage
        navigate={vi.fn()}
        href={
          branchLink +
          '&checkInDate=2099-01-12&checkOutDate=2099-01-14&adults=2&children=1&roomQuantity=2'
        }
      />,
    ),
  );
  expect(host.textContent).toContain('could not be found');
  expect(host.querySelector('a[href^="/checkout"],.branch-map')).toBeNull();
  expect(request.mock.calls.map(([url]) => url)).toEqual([
    '/api' +
      path +
      '/' +
      roomId +
      '?cityCode=JP-TYO&checkInDate=2099-01-12&checkOutDate=2099-01-14&branchId=' +
      branchId,
    '/api' + path + '?cityCode=JP-TYO',
  ]);
});

test('a conflicting branch address cannot be shown as one location', async () => {
  mockBranch(atBranch, [
    atBranch,
    { ...atBranch, roomId: providerId, branchAddress: 'Elsewhere' },
  ]);
  await act(() =>
    root.render(
      <ProviderRoomsPage navigate={vi.fn()} href={path + '?cityCode=JP-TYO'} />,
    ),
  );
  expect(host.textContent).toContain('Retry room list');
  expect(host.querySelector('.room-rate')).toBeNull();
});
test('map pin, zoom, failed tiles, retry and clipboard denial keep the selected address', async () => {
  mockBranch(atBranch);
  const writeText = vi
    .fn()
    .mockResolvedValueOnce(undefined)
    .mockRejectedValueOnce(new Error('blocked'));
  vi.stubGlobal('navigator', { clipboard: { writeText } });
  await act(() =>
    root.render(<RoomDetailsPage navigate={vi.fn()} href={branchLink} />),
  );
  const click = async (selector: string) =>
    act(() => host.querySelector<HTMLButtonElement>(selector)!.click());
  const link = host.querySelector<HTMLAnchorElement>('.location-actions a')!;
  expect(new URL(link.href).searchParams.get('query')).toBe(
    '35.71167,139.79514',
  );
  const images = () => host.querySelectorAll('.branch-map image');
  expect(images().length).toBeGreaterThan(0);
  await act(() =>
    images().forEach((image) => image.dispatchEvent(new Event('load'))),
  );
  expect(host.querySelector('.stay-pin')).toBeTruthy();
  await click('[aria-label="Zoom in"]');
  expect(images()[0]?.getAttribute('href')).toContain('/16/');
  await click('[aria-label="Zoom out"]');
  await act(() => {
    images()[0]!.dispatchEvent(new Event('error'));
  });
  expect(host.textContent).toContain('Map unavailable');
  await click('.map-error button');
  expect(images()[0]?.getAttribute('href')).toContain('/15/');
  await click('.location-actions button');
  expect(writeText).toHaveBeenCalledWith(branchAddress);
  expect(host.textContent).toContain('Address copied');
  await click('.location-actions button');
  expect(host.textContent).toContain('copy it manually');
});
test('an address alone is encoded as one Google Maps query and never gets a guessed pin', async () => {
  const address = '7 A & B, 서울 #12?x=1';
  mockBranch({ ...room, branchAddress: address });
  await act(() =>
    root.render(
      <RoomDetailsPage
        navigate={vi.fn()}
        href={path + '/' + roomId + '?cityCode=JP-TYO'}
      />,
    ),
  );
  const link = new URL(
    host.querySelector<HTMLAnchorElement>('.location-actions a')!.href,
  );
  expect(link.origin).toBe('https://www.google.com');
  expect(link.searchParams.get('query')).toBe(address);
  expect(host.querySelector('.branch-map')).toBeNull();
});

test('a map timeout leaves a working external link and changes of dates preserve the selected branch', async () => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-12-15T03:00:00Z'));
  mockBranch(atBranch);
  await act(() =>
    root.render(<RoomDetailsPage navigate={vi.fn()} href={branchLink} />),
  );
  await act(async () => {
    await vi.advanceTimersByTimeAsync(10001);
  });
  expect(host.textContent).toContain('Map unavailable');
  expect(host.querySelector('.location-actions a')).toBeTruthy();
  const dialog = host.querySelector('dialog.range-dialog')!;
  Object.assign(dialog, {
    showModal: () => dialog.setAttribute('open', ''),
    close: () => dialog.removeAttribute('open'),
  });
  await act(() =>
    host.querySelector<HTMLButtonElement>('.date-action')!.click(),
  );
  await act(() =>
    host.querySelector<HTMLButtonElement>('.range-bottom .rs-button')!.click(),
  );
  const params = new URLSearchParams(location.search);
  expect(params.get('branchId')).toBe(branchId);
  expect(params.get('checkInDate')).toBe('2026-12-16');
  expect(location.pathname).toBe(path + '/' + roomId);
});

test.each(['JP-TYO', 'KR-SEL'])(
  'uses market midnight for %s even when the computer is on another day',
  (code) => {
    expect(suggestedNight(new Date('2026-12-31T14:59:59Z'), code).today).toBe(
      '2026-12-31',
    );
    expect(suggestedNight(new Date('2026-12-31T15:00:00Z'), code).today).toBe(
      '2027-01-01',
    );
  },
);
test('unapproved image paths keep the fallback in fixture mode', async () => {
  vi.stubEnv('DISCOVERY_FIXTURES', 'true');
  await act(() =>
    root.render(
      <RoomGallery
        cityCode="JP-TYO"
        room={{
          ...room,
          images: [
            'https://cdn.roomscanner.local/rooms/../private.jpg',
            'https://other.test/rooms/test.jpg',
          ],
        }}
      />,
    ),
  );
  expect(host.textContent).toContain('Photo unavailable');
});

test.each([true, false])(
  'Back restores the second room or the heading when present=%s',
  async (present) => {
    const href = path + '?cityCode=JP-TYO';
    history.replaceState({ other: 1 }, '', href);
    const second = { ...atBranch, roomId: providerId, roomName: 'Second' };
    const rooms = [atBranch, second];
    mockBranch(atBranch, rooms);
    const renderList = () =>
      act(() =>
        root.render(<ProviderRoomsPage navigate={vi.fn()} href={href} />),
      );
    await renderList();
    const link = host.querySelectorAll<HTMLAnchorElement>('.room-rate a')[1]!;
    await act(() => link.click());
    expect(location.pathname).toContain('/rooms/' + providerId);
    await act(() => root.render(null));
    if (!present) rooms.pop();
    const back = new Promise<void>((resolve) =>
      window.addEventListener('popstate', () => resolve(), { once: true }),
    );
    history.back();
    await back;
    await renderList();
    expect(document.activeElement).toBe(
      present
        ? host.querySelectorAll('.room-rate a')[1]
        : host.querySelector('h1'),
    );
    expect(history.state.other).toBe(1);
    expect(history.state.roomReturn).toBeUndefined();
  },
);
