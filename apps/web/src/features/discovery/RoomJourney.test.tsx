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
const branchId = '01a1f640-bc00-7b4d-8541-4c11297f4950';
const path = '/providers/' + providerId + '/rooms';
const room: Room = {
  roomId,
  branchId,
  roomName: 'Twin Room',
  images: [],
  roomType: 'SINGLE_TWIN_BED',
  pricePerNight: 25,
  amenities: ['KITCHEN'],
  stockBasis: 'CATALOGUE',
  listedQuantity: 3,
  discountPolicy: null,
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
  expect(suggestedNight(new Date('2026-12-30T15:01:00Z'), 'JP-TYO')).toEqual({
    today: '2026-12-31',
    arrival: '2027-01-01',
    departure: '2027-01-02',
  });
  expect(suggestedNight(new Date('2026-12-30T15:01:00Z'), 'KR-SEL')).toEqual(
    suggestedNight(new Date('2026-12-30T15:01:00Z'), 'JP-TYO'),
  );
  expect(
    suggestedNight(new Date('2028-02-28T12:00:00Z'), 'JP-TYO').arrival,
  ).toBe('2028-02-29');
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
          branchId={id ? branchId : undefined}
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
    const dates = dialog.querySelectorAll('input');
    expect(Array.from(dates, (input) => input.value)).toEqual([
      '2026-12-13',
      '2026-12-14',
    ]);
    expect(location.pathname).toBe('/');
    await act(() => dialog.querySelector('button')!.click());
    expect(dialog.open).toBe(false);
    await act(() => trigger.click());
    const setDate = async (index: number, value: string) => {
      const input = dates[index]!;
      Object.getOwnPropertyDescriptor(
        HTMLInputElement.prototype,
        'value',
      )!.set!.call(input, value);
      await act(() => {
        input.dispatchEvent(new Event('change', { bubbles: true }));
      });
    };
    await setDate(0, '2027-01-12');
    expect(dialog.querySelector('[role=alert]')).toBeTruthy();
    await setDate(1, '2027-01-15');
    await act(() =>
      dialog.querySelector<HTMLButtonElement>('button:last-child')!.click(),
    );
    expect(location.pathname).toBe(id ? path + '/' + id : path);
    expect(Object.fromEntries(new URLSearchParams(location.search))).toEqual({
      ...(id ? { branchId } : {}),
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
  expect(href).toBe(
    path + '/' + roomId + '?branchId=' + branchId + '&cityCode=JP-TYO',
  );
  await act(() => root.render(<RoomDetailsPage {...props} href={href} />));
  expect(host.textContent).toContain('Tokyo A Hotel');
  expect(host.textContent).toContain('Listed rooms: 3');
  expect(host.querySelector('a[href^="/checkout"]')).toBeNull();
});
