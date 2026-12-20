import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import { inventory } from './web-sbom.mjs';
import { select } from './plan.mjs';

const build = { revision: 'a'.repeat(40), run: '43', attempt: '2', archive: 'b'.repeat(64) };
const app = '@roomscanner/customer-web@1.0.0';
const packages = { '': { name: '@roomscanner/customer-web', version: '1.0.0',
  dependencies: { react: '1.0.0' }, devDependencies: { vite: '1.0.0' } } };
const components = ['react', 'vite'].map(name => {
  packages['node_modules/' + name] = { version: '1.0.0', dev: name === 'vite',
    integrity: 'sha512-' + Buffer.alloc(64).toString('base64') };
  return { name, type: 'library', version: '1.0.0', 'bom-ref': name + '@1.0.0',
    purl: 'pkg:npm/' + name + '@1.0.0', hashes: [{ alg: 'SHA-512', content: '0'.repeat(128) }] };
});
const refs = components.map(c => c['bom-ref']);
const sample = { bomFormat: 'CycloneDX', version: 1, specVersion: '1.5',
  metadata: { component: { 'bom-ref': app }, author: 'private' }, components,
  dependencies: [{ ref: app, dependsOn: refs }, ...refs.map(ref => ({ ref, dependsOn: [] }))] };
const check = value => inventory(JSON.stringify(value), JSON.stringify({ packages }), build);

test('locked production and build packages are traceable without author data', () => {
  const { report, identity } = check(sample);
  assert.deepEqual(report.components.map(item => item.scope), ['required', 'optional']);
  assert.equal(report.metadata.author, undefined);
  assert.equal(identity.webArchiveSha256, build.archive);
  assert.equal(identity.revision, build.revision);
});

test('missing file and malformed JSON fail closed', () => {
  const result = spawnSync(process.execPath, [fileURLToPath(new URL('./web-sbom.mjs', import.meta.url)),
    'missing-sbom-for-test.json'], { encoding: 'utf8' });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /ENOENT/);
  assert.throws(() => inventory('{'), SyntaxError);
});

test('reject format, package, graph, integrity and credential errors', () => {
  for (const mutate of [
    b => { b.bomFormat = 'wrong'; },
    b => b.components.pop(),
    b => { b.components[0].hashes[0].content = 'a'.repeat(128); },
    b => b.dependencies[0].dependsOn.pop(),
    b => b.dependencies.push({ ref: 'unknown', dependsOn: [] }),
    b => { b.metadata.extra = 'https://user:password@example.invalid'; },
    b => { b.components[0].extra = 'npm_' + 'x'.repeat(32); },
  ]) {
    const copy = structuredClone(sample);
    mutate(copy);
    assert.throws(() => check(copy), /Web SBOM/);
  }
});

test('image-only and web builds need inventory, unrelated services skip web', () => {
  assert.equal(select(['infra/docker/web.conf']).web, true);
  assert.equal(select(['apps/web/src/main.tsx']).web, true);
  assert.equal(select(['services/event-service/src/Event.java']).web, false);
});
