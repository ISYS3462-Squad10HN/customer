import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { refresh } from './refresh-changelog.mjs';

for (const [name, run] of Object.entries({
  unchanged: t => assert.match(refresh(t, () => Buffer.from('before'), true), /current/),
  stale: t => assert.throws(() => refresh(t, () => Buffer.from('after'), true), /stale/),
  empty: t => assert.throws(() => refresh(t, () => Buffer.alloc(0)), /empty/),
  unstable: t => { let n = 0; assert.throws(() => refresh(t, () => Buffer.from(String(n++))), /changed between/); },
  failure: t => { let n = 0; assert.throws(() => refresh(t, () => { if (n++) throw Error('failure'); return Buffer.from('after'); }), /failure/); },
  concurrent: t => { let n = 0; assert.throws(() => refresh(t, () => { if (n++) writeFileSync(t, 'other edit'); return Buffer.from('after'); }), /changed locally/); },
  update: t => { assert.match(refresh(t, () => Buffer.from('after')), /refreshed/); assert.match(refresh(t, () => Buffer.from('after'), true), /current/); },
})) {
  test(name, () => {
    const d = mkdtempSync(join(tmpdir(), 'changelog-test-'));
    try {
      const t = join(d, 'CHANGELOG.md');
      writeFileSync(t, 'before');
      run(t);
      assert.equal(readFileSync(t, 'utf8'), name === 'update' ? 'after' : name === 'concurrent' ? 'other edit' : 'before');
    } finally { rmSync(d, { recursive: true }); }
  });
}

for (const check of [false, true]) {
  for (const generated of ['before', 'after']) {
    test(`rejects a concurrent edit in ${check ? 'check' : 'write'} mode with ${generated === 'before' ? 'unchanged' : 'updated'} generated output`, () => {
      const d = mkdtempSync(join(tmpdir(), 'changelog-test-'));
      try {
        const target = join(d, 'CHANGELOG.md');
        writeFileSync(target, 'before');
        let calls = 0;
        assert.throws(() => refresh(target, () => {
          if (++calls === 2) writeFileSync(target, 'manual edit');
          return Buffer.from(generated);
        }, check), /changed locally during generation/);
        assert.equal(readFileSync(target, 'utf8'), 'manual edit');
      } finally { rmSync(d, { recursive: true, force: true }); }
    });
  }
}
