import assert from 'node:assert/strict';
import test from 'node:test';
import { audit } from './discovery-latency.mjs';

const reply = { atMs: 50, matches: true, current: true, duplicate: false, applied: true, cached: false };
const row = {
  id: 1, source: 'PMS', evidence: 'synthetic', operation: 'search',
  elapsedMs: 75, attempts: 1, outcome: 'results', replies: [reply],
};

test('keeps evidence, source and operation separate and counts retries once per search', () => {
  const summary = audit([
    row,
    { ...row, id: 2, attempts: 2, elapsedMs: 2000, outcome: 'empty' },
    { ...row, id: 3, source: 'PP' },
    { ...row, id: 4, evidence: 'partner' },
    { ...row, id: 5, operation: 'rooms' },
  ]);
  assert.equal(summary.length, 4);
  assert.equal(summary[0].samples, 2);
  assert.equal(summary[0].retries, 1);
  assert.equal(summary[0].aboveProvisional2000Ms, 0);
  assert.equal(summary[1].aboveProvisional2000Ms, null);
  assert.deepEqual(summary[0].allMs, { p50: 75, p95: 2000, max: 2000 });
});

test('an old timeout followed by a successful retry cannot become an empty result', () => {
  const late = { ...reply, current: false, atMs: 2100, applied: false };
  const [summary] = audit([
    { ...row, outcome: 'timeout', elapsedMs: 2001, replies: [late] },
    { ...row, id: 2, replies: [reply, { ...late, duplicate: true }] },
  ]);
  assert.deepEqual(summary.counts, { timeout: 1, results: 1 });
  assert.equal(summary.discarded, 2);
  assert.equal(summary.aboveProvisional2000Ms, 1);
  assert.equal(summary.successMs.p95, 75);
  assert.equal(summary.allMs.p95, 2001);
});

test('an outage has no success distribution and a detail miss is distinct', () => {
  const [outage, miss] = audit([
    { ...row, outcome: 'unavailable', replies: [] },
    { ...row, id: 2, operation: 'detail', outcome: 'missing' },
  ]);
  assert.equal(outage.successMs, null);
  assert.equal(miss.counts.missing, 1);
});

for (const change of [{ duplicate: true }, { matches: false }, { current: false }, { atMs: 76 }]) {
  test('reject use or caching of ' + JSON.stringify(change), () => {
    for (const applied of [false, true]) {
      assert.throws(() => audit([{ ...row, replies: [{ ...reply, ...change, applied, cached: true }] }]),
        /Stale or mismatched/);
    }
  });
}

test('refuses duplicate samples, missing proof, invalid timings and extra raw data', () => {
  assert.throws(() => audit([row, row]), /unique/);
  assert.throws(() => audit([{ ...row, replies: [reply, reply] }]), /Multiple/);
  assert.throws(() => audit([{ ...row, outcome: 'empty', replies: [] }]), /matching/);
  assert.throws(() => audit([{ ...row, elapsedMs: -1 }]), /elapsed/);
  assert.throws(() => audit([{ ...row, outcome: 'timeout' }]), /Timeout/);
  assert.throws(() => audit([{ ...row, headers: {} }]), /fields/);
});
