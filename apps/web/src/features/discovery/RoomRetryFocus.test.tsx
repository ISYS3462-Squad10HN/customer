// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { ProviderRoomsPage } from './ProviderRoomsPage';
import { RoomDetailsPage } from './RoomDetailsPage';

const providerId = '01a1f640-bc00-7cf6-bcad-121d5cd73070';
const roomId = '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9';
const branchId = '01a1f640-bc00-7b4d-8541-4c11297f4950';
const listPath = '/providers/' + providerId + '/rooms';
const query = '?branchId=' + branchId + '&cityCode=JP-TYO';
const provider = { providerId, providerName: 'Tokyo B Hotel', rooms: [] };
const room = {
  roomId,
  branchId,
  roomName: 'Double Room',
  images: [],
  roomType: 'DOUBLE_BED',
  pricePerNight: 58,
  stockBasis: 'CATALOGUE',
  listedQuantity: 4,
  amenities: [],
  discountPolicy: null,
};
const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;

beforeEach(() => {
  document.body.append(host);
  root = createRoot(host);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
});

afterEach(async () => {
  await act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

test.each([
  {
    name: 'room list',
    Page: ProviderRoomsPage,
    path: listPath,
    success: provider,
    title: provider.providerName,
  },
  {
    name: 'room details',
    Page: RoomDetailsPage,
    path: listPath + '/' + roomId,
    success: room,
    title: room.roomName,
  },
])(
  '$name keeps focus on the heading through retry results',
  async ({ Page, path, success, title }) => {
    let respond!: (response: Response) => void;
    const lookup = vi.fn(
      () =>
        new Promise<Response>((resolve) => {
          respond = resolve;
        }),
    );
    vi.stubGlobal('fetch', (url: string) =>
      url.split('?')[0] === '/api' + path
        ? lookup()
        : Promise.resolve(Response.json(provider)),
    );

    await act(() =>
      root.render(<Page href={path + query} navigate={vi.fn()} />),
    );
    const heading = host.querySelector('h1')!;
    expect(document.activeElement).toBe(document.body);

    async function retry() {
      const button = host.querySelector('button')!;
      expect(button.textContent).toContain('Retry');
      await act(() => {
        button.focus();
        button.click();
      });
      expect(host.querySelector('[role="status"]')?.textContent).toContain(
        'Loading',
      );
      expect(document.activeElement).toBe(heading);
    }

    await act(() => respond(new Response(null, { status: 503 })));
    await retry();
    await act(() => respond(new Response(null, { status: 503 })));
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(
      'Could not load',
    );
    expect(document.activeElement).toBe(heading);

    await retry();
    await act(() => respond(Response.json(success)));
    expect(host.querySelector('h1')).toBe(heading);
    expect(heading.textContent).toBe(title);
    expect(document.activeElement).toBe(heading);
    expect(lookup).toHaveBeenCalledTimes(3);
  },
);
