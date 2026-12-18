import assert from 'node:assert/strict';

const base = new URL(process.argv[2]);
assert.ok(base.protocol === 'https:' ||
  (base.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(base.hostname)));
assert.ok(!base.username && !base.password && !base.search && !base.hash);
const endpoint = new URL(base.href);
endpoint.pathname = base.pathname.replace(/\/$/, '') + '/providers/search';

const valid = { city: 'Tokyo', country: 'JP', cityCode: 'JP-TYO', limit: '1' };
for (const [name, query, issue] of [
  ['Tokyo', valid],
  ['expired cursor', { ...valid, cursor: 'stale' }, 'ERR_INVALID_CURSOR'],
  ['wrong country', { ...valid, country: 'KR' }, 'ERR_INVALID_LOCATION'],
]) {
  endpoint.search = new URLSearchParams(query);
  const start = performance.now();
  const response = await fetch(endpoint, { redirect: 'error', signal: AbortSignal.timeout(10000) });
  const body = await response.json();
  console.log(name, response.status, Math.round(performance.now() - start), 'ms');
  assert.equal(response.status, issue ? 400 : 200);
  if (issue) {
    const field = issue === 'ERR_INVALID_CURSOR' ? 'cursor' : 'cityCode';
    assert.ok(body.code === 'VALIDATION_FAILED' && body.details?.some(
      entry => entry.field === field && entry.issue === issue));
  } else {
    assert.ok(body.items?.length === 1 && body.items[0].cityCode === valid.cityCode);
    assert.ok(body.hasMore === true && typeof body.nextCursor === 'string' && body.nextCursor.length > 0);
  }
}
