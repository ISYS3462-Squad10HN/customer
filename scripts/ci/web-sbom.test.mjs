import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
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

test('a ranged direct requirement uses its exact top-level locked package', () => {
  const lock = structuredClone(packages);
  lock[''].dependencies.react = '^1.0.0';
  const bom = structuredClone(sample);
  const verify = () => inventory(JSON.stringify(bom), JSON.stringify({ packages: lock }), build);
  assert.doesNotThrow(verify);

  // A nested version satisfies the range, but isn't the one resolved at the root.
  lock['node_modules/vite/node_modules/react'] = { ...lock['node_modules/react'], version: '1.1.0' };
  bom.components.push({ ...structuredClone(bom.components[0]), version: '1.1.0',
    'bom-ref': 'react@1.1.0', purl: 'pkg:npm/react@1.1.0' });
  bom.dependencies.push({ ref: 'react@1.1.0', dependsOn: [] });
  bom.dependencies[0].dependsOn[0] = 'react@1.1.0';
  assert.throws(verify, /missing direct dependency/);
  bom.dependencies[0].dependsOn[0] = 'react@1.0.0';
  assert.doesNotThrow(verify);
  bom.dependencies[0].dependsOn.shift();
  assert.throws(verify, /missing direct dependency/);
});

test('missing file fails closed', () => {
  const result = spawnSync(process.execPath, [fileURLToPath(new URL('./web-sbom.mjs', import.meta.url)),
    'missing-sbom-for-test.json'], { encoding: 'utf8' });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /ENOENT/);
});

for (const input of ['SBOM', 'lockfile']) {
  test('CLI rejects malformed ' + input + ' JSON without logging its contents', t => {
    const cwd = mkdtempSync(join(tmpdir(), 'web-sbom-'));
    t.after(() => rmSync(cwd, { recursive: true, force: true }));
    mkdirSync(join(cwd, 'apps/web'), { recursive: true });
    mkdirSync(join(cwd, 'ci-images'));
    mkdirSync(join(cwd, 'out'));
    writeFileSync(join(cwd, 'ci-images/web.sha256'), build.archive);
    const marker = 'FAKE_MARKER';
    writeFileSync(join(cwd, 'raw.json'), input === 'SBOM' ? marker : JSON.stringify(sample));
    writeFileSync(join(cwd, 'apps/web/package-lock.json'),
      input === 'lockfile' ? marker : JSON.stringify({ packages }));
    const cli = fileURLToPath(new URL('./web-sbom.mjs', import.meta.url));
    const result = spawnSync(process.execPath, [cli, 'raw.json', 'out'], { cwd, encoding: 'utf8' });
    assert.equal(result.status, 1);
    assert.equal(result.stdout.includes(marker), false);
    assert.equal(result.stderr.includes(marker), false);
    assert.ok(result.stderr.includes('Web SBOM: invalid ' + input + ' JSON'));
    assert.deepEqual(readdirSync(join(cwd, 'out')), []);
  });
}

test('generation failure emits only a fixed message and leaves no evidence files', t => {
  const cwd = mkdtempSync(join(tmpdir(), 'web-sbom-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const web = join(cwd, 'apps/web');
  mkdirSync(web, { recursive: true });
  mkdirSync(join(cwd, 'out'));
  writeFileSync(join(web, 'package.json'), '{"name":"HARMLESS_MARKER", broken}');
  writeFileSync(join(web, 'package-lock.json'), '{"lockfileVersion":3,"packages":{}}');
  const cli = fileURLToPath(new URL('./web-sbom.mjs', import.meta.url));
  const result = spawnSync(process.execPath, [cli, '--generate', 'out'], { cwd, encoding: 'utf8' });
  assert.equal(result.status, 1);
  assert.equal(result.stdout, '');
  assert.equal(result.stderr.trim(), 'Web SBOM: generation failed');
  assert.deepEqual(readdirSync(join(cwd, 'out')), []);
  assert.deepEqual(readdirSync(cwd).sort(), ['apps', 'out']);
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
