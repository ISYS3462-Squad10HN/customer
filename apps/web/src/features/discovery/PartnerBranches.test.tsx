// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, expect, test, vi } from 'vitest';
import { ProviderSearchFeedback } from './ProviderResults';
import { ProviderRoomsPage } from './ProviderRoomsPage';
import { fetchProviderSearch } from './providerSearch';
import {
  readFilterForm,
  parseLocalSearchHref,
  searchParams,
} from './searchCriteria';
import {
  fetchRoomDetail,
  fetchRoomList,
  parseRoomDetailHref,
  parseRoomListHref,
  roomCheckoutHref,
  roomDetailApiUrl,
  roomListApiUrl,
} from './roomList';

const providerId = '10b585c2-146d-4be1-aefb-bffe77ba0749';
const roomId = '8cc667ad-ddec-470a-98b5-a21a8eac2994';
const branchId = '5a785cec-ee98-448e-8867-7db1ac79906b';
const branch = {
  branchId,
  name: 'River House',
  address: '12 Bạch Đằng, Hải Châu, Đà Nẵng',
};
const other = { ...branch, branchId: roomId, name: 'River Annex' };
const market = {
  city: 'Da Nang',
  country: 'VN',
  cityCode: 'VN-DAD',
  sourceSquadId: 'SQUAD-9',
};
const provider = {
  ...market,
  providerId,
  providerName: 'Lantern Hotel',
  category: 'HOTEL',
  offeredRoomTypes: ['DOUBLE_BED'],
  stockBasis: 'CATALOGUE',
  listedRoomCount: 3,
  startingPricePerNight: 45,
  branches: [branch, other],
};
const room = {
  roomId,
  roomName: 'Double',
  roomType: 'DOUBLE_BED',
  branchId,
  branchName: branch.name,
  branchAddress: branch.address,
  cityCode: market.cityCode,
  sourceSquadId: market.sourceSquadId,
  stockBasis: 'CATALOGUE',
  listedQuantity: 3,
  pricePerNight: 45,
  amenities: [],
  images: [],
  discountPolicy: null,
};
const query = 'city=Da+Nang&country=VN&cityCode=VN-DAD';
const path = '/providers/' + providerId + '/rooms';
const scope = '?cityCode=VN-DAD&branchId=' + branchId;
const signal = new AbortController().signal;
afterEach(() => vi.unstubAllGlobals());

test('ANY explicitly includes keywords, retains both returned branches and never infers an address', async () => {
  const parsed = parseLocalSearchHref('/search?' + query);
  if (parsed.kind !== 'valid') throw Error();
  const form = new FormData();
  form.set('matchMode', 'ANY');
  form.set('q', 'Hải Châu');
  const next = readFilterForm(form, parsed.criteria);
  if (next.kind !== 'valid') throw Error();
  const params = searchParams(next.criteria);
  expect(params.get('matchMode')).toBe('ANY');
  expect(params.get('q')).toBe('Hải Châu');
  const request = vi
    .fn()
    .mockResolvedValue(
      Response.json({ items: [provider], nextCursor: null, hasMore: false }),
    );
  vi.stubGlobal('fetch', request);
  const results = await fetchProviderSearch(params.toString(), signal);
  if (results.kind !== 'results') throw Error();
  const markup = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{
        ...results,
        pages: 1,
        continuation: 'ready',
        focusAfterAppend: null,
      }}
      stay={next.criteria}
      retry={vi.fn()}
      loadMore={vi.fn()}
    />,
  );
  const host = document.createElement('div');
  host.innerHTML = markup;
  expect(host.querySelectorAll('a')).toHaveLength(2);
  expect(host.querySelector('.property-branches p')?.textContent).toBe(
    branch.address,
  );
  expect(
    [...host.querySelectorAll('a')].map((a) => a.getAttribute('href')),
  ).toEqual([path + scope, path + scope.replace(branchId, roomId)]);
  expect(host.textContent).not.toContain('available for this stay');
  expect(
    parseLocalSearchHref(
      '/search?city=Tokyo&country=JP&cityCode=JP-TYO&matchMode=ANY',
    ).kind,
  ).toBe('invalid');
});
test.each([
  { branches: [] },
  { branches: [branch, branch] },
  { branches: [{ ...branch, address: ' ' }] },
  { sourceSquadId: 'SQUAD-10' },
  { cityCode: 'VN-HAN' },
])('rejects malformed partner results %o', async (change) => {
  vi.stubGlobal('fetch', async () =>
    Response.json({
      items: [{ ...provider, ...change }],
      nextCursor: null,
      hasMore: false,
    }),
  );
  expect(await fetchProviderSearch(query, signal)).toEqual({
    kind: 'unavailable',
  });
});
test('list pages keep the filter. A new detail read checks the branch without sending the filter to API-05', async () => {
  const selection = parseRoomDetailHref(path + '/' + roomId + scope)!;
  const list = roomListApiUrl(providerId, selection.criteria);
  const detail = roomDetailApiUrl(providerId, roomId, selection.criteria);
  expect(list).toBe('/api' + path + scope);
  expect(detail).toBe('/api' + path + '/' + roomId + '?cityCode=VN-DAD');
  expect(roomCheckoutHref(selection)).toBeUndefined();
  expect(
    parseRoomListHref(path + scope + '&branchId=' + branchId),
  ).toBeUndefined();
  expect(
    parseRoomListHref(path + scope.replace('VN-DAD', 'JP-TYO')),
  ).toBeUndefined();
  const wrong = { ...room, branchId: providerId };
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValueOnce(
        Response.json({ ...provider, rooms: [room, wrong] }),
      )
      .mockResolvedValueOnce(Response.json(wrong))
      .mockResolvedValueOnce(Response.json(room)),
  );
  expect(await fetchRoomList(list, providerId, signal)).toEqual({
    kind: 'unavailable',
  });
  expect(await fetchRoomDetail(detail, roomId, signal, branchId)).toEqual({
    kind: 'unavailable',
  });
  expect(await fetchRoomDetail(detail, roomId, signal, branchId)).toEqual({
    kind: 'detail',
    room,
  });
});
test('load more keeps branch scope, retry keeps the cursor, expiry starts over', async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const host = document.createElement('div');
  const root = createRoot(host);
  const page = {
    providerId,
    providerName: provider.providerName,
    rooms: [room],
    nextCursor: 'opaque+token',
  };
  const request = vi
    .fn()
    .mockResolvedValueOnce(Response.json(page))
    .mockResolvedValueOnce(new Response(null, { status: 503 }))
    .mockResolvedValueOnce(
      Response.json({ code: 'INVALID_CURSOR' }, { status: 400 }),
    )
    .mockResolvedValueOnce(Response.json({ ...page, nextCursor: null }));
  vi.stubGlobal('fetch', request);
  try {
    await act(() =>
      root.render(<ProviderRoomsPage href={path + scope} navigate={vi.fn()} />),
    );
    for (const label of [
      'Load more rooms',
      'Retry more rooms',
      'Restart room list',
    ]) {
      const button = [...host.querySelectorAll('button')].find(
        (b) => b.textContent === label,
      )!;
      await act(() => button.click());
    }
    const first = '/api' + path + scope;
    const more = first + '&cursor=opaque%2Btoken';
    expect(request.mock.calls.map((c) => c[0])).toEqual([
      first,
      more,
      more,
      first,
    ]);
    expect(host.textContent).toContain(branch.address);
    expect(host.textContent).not.toContain('checkout');
  } finally {
    act(() => root.unmount());
  }
});
