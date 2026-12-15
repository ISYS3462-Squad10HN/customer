// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { StayDates, suggestedNight } from './StayDates';
import { RoomGallery } from './RoomGallery';
import { RoomDetailsPage } from './RoomDetailsPage';
import { ProviderRoomsPage } from './ProviderRoomsPage';
import type { Room } from './roomList';

const providerId = '01a1f640-bc00-7cf6-bcad-121d5cd73071';
const roomId = '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9';
const path = '/providers/' + providerId + '/rooms';
const room: Room = {
  roomId,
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

test('gallery uses approved room photos, wraps and recovers from missing files', async () => {
  const images = [
    'https://cdn.roomscanner.local/rooms/a.webp',
    'https://cdn.roomscanner.local/rooms/b.webp',
    'https://example.org/other.webp',
  ];
  await act(() => root.render(<RoomGallery room={{ ...room, images }} />));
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
});

test('the enlarged viewer shares its selected photo with the room gallery', async () => {
  const images = [
    'https://cdn.roomscanner.local/rooms/a.webp',
    'https://cdn.roomscanner.local/rooms/b.webp',
  ];
  await act(() => root.render(<RoomGallery room={{ ...room, images }} />));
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
  const list = { providerId, providerName: 'Tokyo A Hotel', rooms: [room] };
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
    rooms: [other, room],
  };
  const provider = {
    providerId,
    providerName: 'Tokyo A Hotel',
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
