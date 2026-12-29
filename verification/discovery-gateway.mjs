// Run only against the loopback fixture configured in discovery-gateway.yml.
import assert from 'node:assert/strict';

const base = 'http://127.0.0.1:18430/api/providers';
const provider = '01a1f640-bc00-7cf6-bcad-121d5cd73070';
const room = 'a6a60a92-6c40-31b0-82a3-6447946d55e1';
const tokyo = '/search?city=Tokyo&country=JP&cityCode=JP-TYO';
const exact =
  tokyo + '&limit=1&roomTypes=DOUBLE_BED&amenities=FREE_WIFI&amenities=KITCHEN';
const stay =
  '&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=1&adults=2&children=0';
const rooms = '/' + provider + '/rooms';
let requests = 0;
async function get(path, status) {
  const response = await fetch(base + path, {
    redirect: 'error',
    signal: AbortSignal.timeout(10000),
  });
  requests++;
  assert.equal(response.status, status, path);
  if (status === 200)
    assert.match(response.headers.get('cache-control') ?? '', /no-store/);
  return response.json();
}

// No search, session or previous list to supply the room identity.
const detail = await get(rooms + '/' + room + '?cityCode=JP-TYO', 200);
assert.equal(detail.roomId, room);
assert.equal(detail.stockBasis, 'CATALOGUE');
const listing = await get(rooms + '?cityCode=JP-TYO', 200);
assert.equal(listing.providerId, provider);
assert.ok(
  listing.rooms.some(
    (r) => r.roomId === room && r.branchId === detail.branchId,
  ),
);
await get(rooms + '/' + room, 400);
// Use an available wrong market. Seoul is deliberately unavailable below.
await get(rooms + '/' + room + '?cityCode=KR-PUS', 404);
await get(rooms + '/00000000-0000-0000-0000-000000000000?cityCode=JP-TYO', 404);

const first = await get(exact + stay, 200);
assert.equal(first.items.length, 1);
assert.equal(first.items[0].providerId, provider);
assert.equal(first.items[0].totalAvailableRooms, 4);
assert.equal(first.items[0].startingPricePerNight, 58);
assert.ok(first.hasMore && first.nextCursor);
const second = await get(
  exact + stay + '&cursor=' + encodeURIComponent(first.nextCursor),
  200,
);
assert.equal(second.items.length, 1);
assert.notEqual(second.items[0].providerId, provider);
assert.notEqual(second.nextCursor, first.nextCursor);
const cursorError = await get(tokyo + '&cursor=invalid', 400);
assert.equal(cursorError.details[0].issue, 'ERR_INVALID_CURSOR');
await get(tokyo + '&roomTypes=UNKNOWN', 400);
await get('/search?city=Tokyo&country=KR&cityCode=JP-TYO', 400);
const empty = await get(tokyo + '&q=nomatchingname', 200);
assert.deepEqual(empty, { items: [], nextCursor: null, hasMore: false });
for (const query of [
  'city=Seoul&country=KR&cityCode=KR-SEL',
  'city=Hanoi&country=VN&cityCode=VN-HAN',
]) {
  const outage = await get('/search?' + query, 503);
  assert.equal(outage.code, 'SEARCH_UNAVAILABLE');
  assert.ok(outage.traceId);
  assert.equal(outage.items, undefined);
}
console.log(
  'Passed ' +
    requests +
    ' gateway reads with synthetic Tokyo, Seoul outage and no PMS adapter.',
);
