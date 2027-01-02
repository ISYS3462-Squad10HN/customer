// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import type { HotelReviewClient } from './hotelReviews';
import type { Room } from './roomList';

const providerId = '01a1f640-bc00-7cf6-bcad-121d5cd73071';
const roomId = '01a1f640-bc00-7f6d-ae9a-0c2ace5710e9';
const branchId = '01a1f640-bc00-7cf6-bcad-121d5cd73072';
const path = `/providers/${providerId}/rooms`;
const cityCode = 'TH-BKK';
const sharedCity = {
  cityCode,
  countryCode: 'TH',
  name: 'Bangkok',
  timeZone: 'Asia/Bangkok',
  squadCode: 'SQUAD-9',
};
const stay = {
  cityCode,
  // A dated shared deep link still browses a catalogue after the stay expires.
  checkInDate: '2026-12-12',
  checkOutDate: '2026-12-15',
  adults: 6,
  children: 0,
  roomQuantity: 6,
};
const room: Room = {
  roomId,
  branchId,
  branchAddress: '1 Test Street',
  images: [],
  discountPolicy: null,
  roomName: 'Twin Room',
  roomType: 'SINGLE_TWIN_BED',
  pricePerNight: 58,
  amenities: ['FREE_WIFI'],
  stockBasis: 'CATALOGUE',
  listedQuantity: 4,
};
const availableRating = {
  overallAverage: 4.5,
  reviewCount: 40,
  asOf: '2027-01-01T14:20:00.123456Z',
  missingSources: [],
};
const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;

beforeEach(() => {
  vi.stubEnv('VITE_PMS_MARKETS', JSON.stringify([sharedCity]));
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.resetModules();
  document.body.append(host);
  root = createRoot(host);
  history.replaceState(null, '', '/');
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  vi.resetModules();
});

function installCatalogue(
  rating?: unknown,
  loadRoom: () => Response = () => Response.json(room),
) {
  const fetch = vi.fn(async (url: string) => {
    const request = new URL(url, location.origin);
    if (request.pathname === '/api' + path + '/' + roomId) return loadRoom();
    if (request.pathname === '/api' + path)
      return Response.json({
        providerId,
        category: 'HOTEL',
        providerName: 'Bangkok Riverside Hotel',
        rating,
        rooms: [room],
      });
    throw new Error('Unexpected request: ' + url);
  });
  vi.stubGlobal('fetch', fetch);
  return fetch;
}

test('a registered shared hotel links to listings and room detail without starting checkout', async () => {
  const { ProviderSearchFeedback } = await import('./ProviderResults');
  const { ProviderRoomsPage } = await import('./ProviderRoomsPage');
  const { RoomDetailsPage } = await import('./RoomDetailsPage');
  const fetch = installCatalogue(availableRating);
  await act(() =>
    root.render(
      <ProviderSearchFeedback
        state={{
          kind: 'results',
          pages: 1,
          nextCursor: null,
          continuation: 'ready',
          focusAfterAppend: null,
          providers: [
            {
              providerId,
              providerName: 'Bangkok Riverside Hotel',
              category: 'HOTEL',
              stockBasis: 'CATALOGUE',
              listedRoomCount: 4,
              startingPricePerNight: 58,
              sourceSquadId: 'SQUAD-9',
              rating: availableRating,
            },
          ],
        }}
        stay={stay}
        retry={vi.fn()}
        loadMore={vi.fn()}
      />,
    ),
  );
  const hotel = host.querySelector<HTMLAnchorElement>(
    '[aria-label="View rooms at Bangkok Riverside Hotel"]',
  );
  expect(hotel?.pathname).toBe(path);
  expect(new URL(hotel!.href).searchParams.get('cityCode')).toBe(cityCode);
  expect(host.textContent).toContain('4.5 out of 5');
  expect(host.textContent).toContain('40 reviews');
  expect(host.textContent).not.toContain('4 rooms available');
  expect(host.textContent).not.toContain('Choose dates');
  await act(() =>
    root.render(<ProviderRoomsPage href={hotel!.href} navigate={vi.fn()} />),
  );
  expect(host.querySelector('h1')?.textContent).toBe('Bangkok Riverside Hotel');
  const ratingSection = host.querySelector('[aria-labelledby="hotel-rating"]');
  expect(ratingSection?.textContent).toContain('4.5 out of 5');
  expect(ratingSection?.querySelector('time')?.dateTime).toBe(
    availableRating.asOf,
  );
  const listing = host.querySelector<HTMLAnchorElement>('[data-room-link]');
  expect(listing?.pathname).toBe(path + '/' + roomId);
  expect(new URL(listing!.href).searchParams.get('branchId')).toBe(branchId);
  expect(host.textContent).toContain('Listed rooms: 4');
  expect(host.querySelector('.stay-period')).toBeNull();
  expect(host.querySelector('.stay-party')).toBeNull();
  expect(new URL(listing!.href).searchParams.get('roomQuantity')).toBe('6');
  expect(host.textContent).not.toContain(
    'Final price and availability are confirmed at checkout',
  );
  const listingHref = listing!.href;
  await act(() =>
    root.render(<RoomDetailsPage href={listingHref} navigate={vi.fn()} />),
  );
  expect(host.querySelector('h1')?.textContent).toBe('Twin Room');
  expect(host.textContent).toContain(
    'Booking for shared listings is not available',
  );
  expect(host.textContent).not.toContain('Choose dates');
  expect(host.querySelector('a[href^="/checkout"]')).toBeNull();
  const { checkoutSelection } = await import('./roomList');
  const checkout = new URL('/checkout', location.origin);
  checkout.search = new URL(listingHref).search;
  checkout.searchParams.set('providerId', providerId);
  checkout.searchParams.set('roomId', roomId);
  expect(checkoutSelection(checkout.href)).toBeUndefined();
  expect(fetch.mock.calls.map(([url]) => url)).toEqual([
    '/api' + path + '?cityCode=' + cityCode,
    '/api' + path + '/' + roomId + '?cityCode=' + cityCode,
    '/api' + path + '?cityCode=' + cityCode,
  ]);
});

const partnerStay = {
  ...stay,
  checkInDate: '2099-04-12',
  checkOutDate: '2099-04-15',
  adults: 5,
  children: 1,
};

test('an enabled partner handoff preserves a cold room link without trusting listing prices or counts', async () => {
  const { RoomDetailsPage } = await import('./RoomDetailsPage');
  const { checkoutSelection, roomDetailHref } = await import('./roomList');
  const { afterSignIn, signInHref } = await import('../../app/routes');
  const fetch = installCatalogue();
  const canStartPartnerCheckout = vi.fn(() => true);
  const coldLink = roomDetailHref(providerId, roomId, partnerStay, branchId)!;
  await act(() =>
    root.render(
      <RoomDetailsPage
        href={coldLink}
        navigate={vi.fn()}
        canStartPartnerCheckout={canStartPartnerCheckout}
      />,
    ),
  );

  expect(canStartPartnerCheckout).toHaveBeenCalledWith(cityCode, 'SQUAD-9');
  const checkout = host.querySelector<HTMLAnchorElement>(
    'a[href^="/checkout?"]',
  )!;
  expect(checkout.textContent).toBe('Check price and availability');
  const target = checkout.pathname + checkout.search;
  expect(
    afterSignIn(signInHref(target), {
      status: 'signed-in',
      admin: false,
      premium: false,
    }),
  ).toBe(target);
  expect(Object.fromEntries(new URL(checkout.href).searchParams)).toEqual({
    providerId,
    roomId,
    branchId,
    cityCode,
    checkInDate: partnerStay.checkInDate,
    checkOutDate: partnerStay.checkOutDate,
    adults: '5',
    children: '1',
    roomQuantity: '6',
  });
  expect(checkoutSelection(target)).toBeUndefined();
  expect(host.textContent).not.toContain('Available for this stay');
  expect(fetch.mock.calls.map(([url]) => url)).toEqual([
    '/api' + path + '/' + roomId + '?cityCode=' + cityCode,
    '/api' + path + '?cityCode=' + cityCode,
  ]);
});

test('partner links preserve an absent branch and reject conflicting room identity', async () => {
  const { parseRoomDetailHref, partnerRoomCheckoutHref, roomDetailHref } =
    await import('./roomList');
  const branchless = parseRoomDetailHref(
    roomDetailHref(providerId, roomId, partnerStay)!,
  )!;
  const checkout = new URL(
    partnerRoomCheckoutHref(branchless, room)!,
    location.origin,
  );
  expect(checkout.searchParams.has('branchId')).toBe(false);
  expect(
    partnerRoomCheckoutHref({ ...branchless, providerId: 'invalid-id' }, room),
  ).toBeUndefined();
  expect(
    partnerRoomCheckoutHref(branchless, { ...room, roomId: providerId }),
  ).toBeUndefined();
  expect(
    partnerRoomCheckoutHref({ ...branchless, branchId: providerId }, room),
  ).toBeUndefined();
});

test.each(['wrong branch', 'withdrawn room'] as const)(
  'the shared handoff is withheld for a %s',
  async (failure) => {
    const { RoomDetailsPage } = await import('./RoomDetailsPage');
    const { roomDetailHref } = await import('./roomList');
    installCatalogue(undefined, () =>
      failure === 'wrong branch'
        ? Response.json({ ...room, branchId: providerId })
        : Response.json({ code: 'NOT_FOUND' }, { status: 404 }),
    );
    await act(() =>
      root.render(
        <RoomDetailsPage
          href={roomDetailHref(providerId, roomId, partnerStay, branchId)!}
          navigate={vi.fn()}
          canStartPartnerCheckout={() => true}
        />,
      ),
    );
    expect(host.querySelector('a[href^="/checkout"]')).toBeNull();
    if (failure === 'wrong branch') {
      expect(host.querySelector('[role="alert"]')?.textContent).toContain(
        'no longer matches the selected branch',
      );
    } else {
      const search = host.querySelector<HTMLAnchorElement>(
        'a[href^="/search?"]',
      )!;
      expect(search.textContent).toBe('Find another room in Search');
      expect(new URL(search.href).searchParams.get('cityCode')).toBe(cityCode);
      expect(new URL(search.href).searchParams.get('children')).toBe('1');
    }
  },
);

test('with an enabled partner market, past dates send the customer back to Search', async () => {
  const { RoomDetailsPage } = await import('./RoomDetailsPage');
  const { roomDetailHref } = await import('./roomList');
  installCatalogue();
  const dated = {
    ...stay,
    checkInDate: '2000-01-01',
    checkOutDate: '2000-01-02',
  };
  await act(() =>
    root.render(
      <RoomDetailsPage
        href={roomDetailHref(providerId, roomId, dated, branchId)!}
        navigate={vi.fn()}
        canStartPartnerCheckout={() => true}
      />,
    ),
  );
  expect(host.querySelector('a[href^="/checkout"]')).toBeNull();
  expect(host.textContent).toContain('Edit stay in Search');
});

describe('fresh hotel links retain room listings for independent rating states', () => {
  test.each([
    [
      'verified zero',
      { ...availableRating, overallAverage: null, reviewCount: 0 },
      'No reviews yet',
    ],
    [
      'partial zero',
      {
        ...availableRating,
        overallAverage: null,
        reviewCount: 0,
        missingSources: ['SQUAD-9'],
      },
      'Some ratings are unavailable',
    ],
    [
      'partial positive',
      { ...availableRating, missingSources: ['SQUAD-10'] },
      '4.5 out of 5',
    ],
    [
      'both unavailable',
      {
        overallAverage: null,
        reviewCount: null,
        asOf: null,
        missingSources: ['SQUAD-9', 'SQUAD-10'],
      },
      'Ratings are unavailable',
    ],
    ['legacy response', undefined, null],
    ['contradictory rating', { ...availableRating, reviewCount: 0 }, null],
    [
      'duplicate missing source',
      { ...availableRating, missingSources: ['SQUAD-9', 'SQUAD-9'] },
      null,
    ],
    [
      'invalid timestamp',
      { ...availableRating, asOf: '2027-02-30T18:00:00Z' },
      null,
    ],
  ])('%s', async (_name, value, expected) => {
    const { ProviderRoomsPage } = await import('./ProviderRoomsPage');
    const fetch = installCatalogue(value);
    await act(() =>
      root.render(
        <ProviderRoomsPage
          href={`${path}?cityCode=${cityCode}`}
          navigate={vi.fn()}
        />,
      ),
    );
    expect(host.querySelector('h1')?.textContent).toBe(
      'Bangkok Riverside Hotel',
    );
    expect(host.querySelector('[data-room-link]')).not.toBeNull();
    const rating = host.querySelector('[aria-labelledby="hotel-rating"]');
    if (expected) expect(rating?.textContent).toContain(expected);
    else expect(rating).toBeNull();
    if (_name !== 'verified zero')
      expect(host.textContent).not.toContain('No reviews yet');
    expect(fetch).toHaveBeenCalledTimes(1);
  });
});

const publicReview = {
  reviewId: '4c785bc2-146d-4be1-aefb-bffe77ba0701',
  reviewerName: 'Anonymous',
  overall: 5,
  subcategoryScores: { ROOM: 4 },
  presetFeedback: [{ subcategory: 'ROOM', label: '<b>Quiet room</b>' }],
  comment: '<script>Only plain text</script>',
  createdAt: '2026-12-21T01:00:00Z',
  updatedAt: '2026-12-22T01:00:00Z',
  customerId: 'not public',
};
const secondReview = {
  ...publicReview,
  reviewId: '4c785bc2-146d-4be1-aefb-bffe77ba0702',
  comment: 'A second review',
  createdAt: '2026-12-20T01:00:00Z',
};
type ReviewRead = HotelReviewClient['read'];
type ReviewRequest = Parameters<ReviewRead>[0];
const page = (
  req: ReviewRequest,
  items: unknown[],
  nextCursor: string | null = null,
) => ({
  kind: 'ok' as const,
  page: {
    providerId: req.providerId,
    cityCode: req.cityCode,
    source: req.source,
    items,
    nextCursor,
  },
});
const source = (value: 'local' | 'partner') =>
  host.querySelector<HTMLElement>(
    `[aria-labelledby="hotel-reviews-${value}"]`,
  )!;

async function openReviews(
  read: ReviewRead,
  sources: HotelReviewClient['sources'] = ['local', 'partner'],
) {
  const { CustomerPortal } = await import('../../app/CustomerPortal');
  const { ProviderRoomsPage } = await import('./ProviderRoomsPage');
  history.replaceState(null, '', `${path}?cityCode=${cityCode}`);
  await act(() =>
    root.render(
      <CustomerPortal
        pages={{
          providerRooms: (props) => (
            <ProviderRoomsPage {...props} reviewsClient={{ read, sources }} />
          ),
        }}
      />,
    ),
  );
}

test('normal guest hotel route renders no public review list or network request by default', async () => {
  const fetch = installCatalogue(availableRating);
  const { CustomerPortal } = await import('../../app/CustomerPortal');
  history.replaceState(null, '', `${path}?cityCode=${cityCode}`);
  await act(() => root.render(<CustomerPortal />));
  expect(host.querySelector('[data-room-link]')).not.toBeNull();
  expect(host.querySelector('#hotel-rating')).not.toBeNull();
  expect(host.querySelector('#hotel-reviews')).toBeNull();
  expect(fetch.mock.calls.map(([url]) => url.split('?')[0])).toEqual([
    '/api' + path,
  ]);
});

test('the guest detail reads each injected source in isolation and escapes public feedback', async () => {
  installCatalogue(availableRating);
  const read = vi.fn<ReviewRead>(async (req) =>
    req.source === 'local'
      ? page(req, [])
      : req.cursor === 'partner-next'
        ? page(req, [publicReview, secondReview])
        : page(req, [publicReview], 'partner-next'),
  );
  await openReviews(read);
  expect(host.querySelector('[data-room-link]')).not.toBeNull();
  expect(source('local').textContent).toContain('No reviews from this portal.');
  const partner = source('partner');
  expect(partner.textContent).toContain('<script>Only plain text</script>');
  expect(partner.textContent).toContain('Room: <b>Quiet room</b>');
  expect(partner.querySelector('script')).toBeNull();
  expect(partner.querySelector('b')).toBeNull();
  expect(partner.textContent).not.toContain('not public');
  const more = partner.querySelector('button')!;
  more.focus();
  await act(() => more.click());
  expect(partner.querySelectorAll('.hotel-review')).toHaveLength(2);
  expect(partner.textContent).toContain('A second review');
  expect(document.activeElement).toBe(partner.querySelector('h3'));
  expect(
    read.mock.calls.map(([req]) => ({
      source: req.source,
      cursor: req.cursor,
      providerId: req.providerId,
      cityCode: req.cityCode,
      limit: req.limit,
    })),
  ).toEqual([
    { source: 'local', cursor: undefined, providerId, cityCode, limit: 10 },
    { source: 'partner', cursor: undefined, providerId, cityCode, limit: 10 },
    {
      source: 'partner',
      cursor: 'partner-next',
      providerId,
      cityCode,
      limit: 10,
    },
  ]);
});

test('partner outage, cursor loop, scope mismatch and expiry never hide local reviews or the room list', async () => {
  installCatalogue();
  let partnerCalls = 0;
  const read = vi.fn<ReviewRead>(async (req) => {
    if (req.source === 'local') return page(req, [publicReview]);
    switch (++partnerCalls) {
      case 1:
        return { kind: 'unavailable' };
      case 2:
        return {
          kind: 'ok',
          page: { ...page(req, [publicReview]).page, cityCode: 'TH-HKT' },
        };
      case 3:
        return page(req, [secondReview], 'next');
      case 4:
        return page(req, [secondReview], 'next');
      case 5:
        return { kind: 'expired' };
      default:
        return page(req, []);
    }
  });
  await openReviews(read);
  const partner = source('partner');
  const click = () => act(() => partner.querySelector('button')!.click());
  expect(partner.textContent).toContain('temporarily unavailable');
  expect(partner.textContent).not.toContain('No reviews');
  expect(source('local').textContent).toContain('Only plain text');
  await click();
  expect(partner.textContent).toContain('temporarily unavailable');
  expect(partner.textContent).not.toContain('Only plain text');
  await click();
  expect(partner.textContent).toContain('A second review');
  await click();
  expect(partner.textContent).toContain('temporarily unavailable');
  expect(partner.querySelectorAll('.hotel-review')).toHaveLength(1);
  await click();
  expect(partner.textContent).toContain('can no longer be continued');
  expect(partner.querySelector('.hotel-review')).toBeNull();
  expect(source('local').textContent).toContain('Only plain text');
  await click();
  expect(partner.textContent).toContain('No reviews from the partner portal');
  expect(host.querySelector('[data-room-link]')).not.toBeNull();
  expect(
    read.mock.calls
      .filter(([req]) => req.source === 'partner')
      .map(([req]) => req.cursor),
  ).toEqual([undefined, undefined, undefined, 'next', 'next', undefined]);
});

test('leaving the hotel aborts in-flight review requests and discards the old reply', async () => {
  installCatalogue();
  let finish!: (value: Awaited<ReturnType<ReviewRead>>) => void;
  const read = vi.fn<ReviewRead>(
    () =>
      new Promise((resolve) => {
        finish = resolve;
      }),
  );
  await openReviews(read, ['partner']);
  const [req] = read.mock.calls[0]!;
  expect(source('partner').textContent).toContain('Loading reviews');
  const { navigate } = await import('../../app/navigation');
  await act(() => navigate('/'));
  expect(req.signal.aborted).toBe(true);
  await act(() => finish(page(req, [publicReview])));
  expect(host.querySelector('#hotel-reviews')).toBeNull();
  expect(host.textContent).not.toContain('Only plain text');
});

test.each([
  ['private or malformed ID', { reviewId: 'not-an-opaque-public-id' }],
  ['missing display name', { reviewerName: ' ' }],
  ['out-of-range score', { overall: 6 }],
  ['unrecognized subcategory', { subcategoryScores: { STAFF: 4 } }],
  ['empty subcategory field', { subcategoryScores: {} }],
  [
    'overlong preset label',
    { presetFeedback: [{ subcategory: 'ROOM', label: 'x'.repeat(121) }] },
  ],
  [
    'too many same-category labels',
    {
      presetFeedback: ['A', 'B', 'C'].map((label) => ({
        subcategory: 'ROOM',
        label,
      })),
    },
  ],
  ['overlong comment', { comment: 'word '.repeat(1001) }],
  ['edit before create', { updatedAt: '2026-12-01T01:00:00Z' }],
])(
  'the public review reader rejects %s without hiding room listings',
  async (_name, edit) => {
    installCatalogue();
    await openReviews(
      (req) => Promise.resolve(page(req, [{ ...publicReview, ...edit }])),
      ['partner'],
    );
    expect(source('partner').textContent).toContain('temporarily unavailable');
    expect(source('partner').querySelector('.hotel-review')).toBeNull();
    expect(host.querySelector('[data-room-link]')).not.toBeNull();
  },
);

test('a withdrawn review scope clears its page and leaves the other source intact', async () => {
  installCatalogue();
  const read: ReviewRead = async (req) =>
    req.source === 'local'
      ? page(req, [{ ...publicReview, comment: null, subcategoryScores: null }])
      : req.cursor
        ? { kind: 'missing' }
        : page(req, [secondReview], 'next');
  await openReviews(read);
  expect(source('local').textContent).toContain('Room: <b>Quiet room</b>');
  expect(source('local').textContent).not.toContain('Only plain text');
  await act(() => source('partner').querySelector('button')!.click());
  expect(source('partner').textContent).toContain(
    'are not shared for this hotel',
  );
  expect(source('partner').textContent).not.toContain('A second review');
  expect(source('local').querySelector('.hotel-review')).not.toBeNull();
});

test('a successful hotel lookup with no shared rooms never offers date availability', async () => {
  const { ProviderRoomsPage } = await import('./ProviderRoomsPage');
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(
      Response.json({
        providerId,
        providerName: 'Bangkok Riverside Hotel',
        category: 'HOTEL',
        rooms: [],
        rating: availableRating,
      }),
    ),
  );
  await act(() =>
    root.render(
      <ProviderRoomsPage
        href={`${path}?cityCode=${cityCode}&checkInDate=2027-01-15&checkOutDate=2027-01-16`}
        navigate={vi.fn()}
      />,
    ),
  );
  expect(host.textContent).toContain(
    'This provider has no shared room listings',
  );
  expect(host.textContent).toContain('4.5 out of 5');
  expect(host.textContent).not.toContain('No rooms available for this stay');
  expect(host.textContent).not.toContain('Browse rooms without dates');
});
