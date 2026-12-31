import assert from 'node:assert/strict';
import { readFileSync, mkdtempSync, unlinkSync, rmdirSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import { mediaInputs } from './web-media-inputs.mjs';

const local = { origin: 'https://local.example', pathPrefix: '/api/catalogue-media/' };
const shared = { 'SQUAD-9': { origin: 'https://shared.example', pathPrefix: '/photos/' } };
const prod = { origin: 'https://production.example', pathPrefix: '/images/' };
const prodShared = { 'SQUAD-9': { origin: 'https://production-shared.example', pathPrefix: '/photos/' } };
const config = {
  TESTING_LOCAL_MEDIA_SCOPE: JSON.stringify(local),
  TESTING_SHARED_MEDIA_SCOPES: JSON.stringify(shared),
  PRODUCTION_LOCAL_MEDIA_SCOPE: JSON.stringify(prod),
  PRODUCTION_SHARED_MEDIA_SCOPES: JSON.stringify(prodShared),
};
const main = { MEDIA_EVENT: 'push', MEDIA_REF: 'refs/heads/main', MEDIA_REF_PROTECTED: 'true', MEDIA_TESTING: 'true' };
const release = { MEDIA_EVENT: 'release', MEDIA_REF: 'refs/tags/web/v1.0.0', MEDIA_TESTING: 'false' };
const blank = { local: '', shared: '' };

test('normal Testing and release builds select only their own public profile', () => {
  assert.deepEqual(mediaInputs({ ...config, ...main }), { local: JSON.stringify(local), shared: JSON.stringify(shared) });
  assert.deepEqual(mediaInputs({ ...config, ...main, MEDIA_EVENT: 'workflow_dispatch' }), mediaInputs({ ...config, ...main }));
  assert.deepEqual(mediaInputs({ ...config, ...release }), { local: JSON.stringify(prod), shared: JSON.stringify(prodShared) });
});

test('unset profiles never fall through to the other environment', () => {
  assert.deepEqual(mediaInputs({ ...main }), blank);
  assert.deepEqual(mediaInputs({ ...release }), blank);
  assert.deepEqual(mediaInputs({ ...config, ...release, PRODUCTION_LOCAL_MEDIA_SCOPE: '', PRODUCTION_SHARED_MEDIA_SCOPES: '' }), blank);
  assert.deepEqual(mediaInputs({ ...config, ...main, TESTING_LOCAL_MEDIA_SCOPE: '', TESTING_SHARED_MEDIA_SCOPES: '' }), blank);
});

test('PR and unexpected contexts cannot consume deployment scopes', () => {
  for (const context of [
    { ...main, MEDIA_EVENT: 'pull_request' },
    { ...main, MEDIA_REF: 'refs/heads/feature' },
    { ...main, MEDIA_TESTING: 'false' },
    { ...main, MEDIA_REF_PROTECTED: 'false' },
    { ...release, MEDIA_TESTING: 'true' },
    { MEDIA_EVENT: 'schedule' },
  ]) assert.deepEqual(mediaInputs({ ...config, ...context }), blank);
});

test('invalid nonpublic configuration is refused without printing the value', () => {
  const failure = /Invalid TESTING_LOCAL_MEDIA_SCOPE/;
  for (const raw of ['not-json', '{"origin":"http://example.com","pathPrefix":"/images/"}',
    '{"origin":"https://example.com","pathPrefix":"/images/","unexpected":"value"}',
    '{"origin":"https://example.com/private","pathPrefix":"/images/"}',
    '{"origin":"https://example.com","pathPrefix":"/images/?q=x"}']) {
    assert.throws(() => mediaInputs({ ...main, TESTING_LOCAL_MEDIA_SCOPE: raw }), failure);
  }
  assert.throws(() => mediaInputs({ ...main, TESTING_SHARED_MEDIA_SCOPES: '[]' }), /Invalid TESTING_SHARED_MEDIA_SCOPES/);
});

test('CI passes outputs only to the existing web bundle step; release reuses component CI', () => {
  const ci = readFileSync(new URL('../../.github/workflows/ci.yml', import.meta.url), 'utf8');
  const step = ci.split('      - name: Type-check and bundle')[1].split('      - name:')[0];
  assert.ok(ci.includes('run: node scripts/ci/web-media-inputs.mjs'));
  const selector = ci.split('      - name: Select optional public web media inputs')[1].split('      - name:')[0];
  const testingGuard = "inputs.testing_discovery_fixture == true && github.ref == 'refs/heads/main' && github.ref_protected == true && (github.event_name == 'push' || github.event_name == 'workflow_dispatch')";
  const productionGuard = "github.event_name == 'release' && inputs.testing_discovery_fixture != true";
  for (const [name, variable, guard] of [
    ['TESTING_LOCAL_MEDIA_SCOPE', 'ROOMSCANNER_TESTING_LOCAL_ROOM_MEDIA_SCOPE', testingGuard],
    ['TESTING_SHARED_MEDIA_SCOPES', 'ROOMSCANNER_TESTING_PMS_ROOM_MEDIA_ORIGINS', testingGuard],
    ['PRODUCTION_LOCAL_MEDIA_SCOPE', 'ROOMSCANNER_PRODUCTION_LOCAL_ROOM_MEDIA_SCOPE', productionGuard],
    ['PRODUCTION_SHARED_MEDIA_SCOPES', 'ROOMSCANNER_PRODUCTION_PMS_ROOM_MEDIA_ORIGINS', productionGuard],
  ]) {
    const expression = '${{ ' + guard + ' && vars.' + variable + " || '' }}";
    assert.ok(selector.includes(`${name}: ${expression}`));
  }
  assert.match(step, /VITE_LOCAL_ROOM_MEDIA_SCOPE: \$\{\{ steps\.web_media\.outputs\.local \}\}/);
  assert.match(step, /VITE_PMS_ROOM_MEDIA_ORIGINS: \$\{\{ steps\.web_media\.outputs\.shared \}\}/);
  assert.match(step, /run: npm run build/);
  assert.match(readFileSync(new URL('../../.github/workflows/release.yml', import.meta.url), 'utf8'), /uses: \.\/\.github\/workflows\/ci\.yml/);
});
test('the CLI writes only the two compact bundle values to its output file', () => {
  const dir = mkdtempSync(join(tmpdir(), 'room-media-ci-'));
  try {
    const output = join(dir, 'outputs');
    const cli = fileURLToPath(new URL('./web-media-inputs.mjs', import.meta.url));
    const result = spawnSync(process.execPath, [cli], { encoding: 'utf8', env: { ...process.env,
      ...config, ...main, GITHUB_OUTPUT: output } });
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout, '');
    assert.equal(readFileSync(output, 'utf8'), `local=${JSON.stringify(local)}\nshared=${JSON.stringify(shared)}\n`);
    const disabled = join(dir, 'disabled');
    const empty = spawnSync(process.execPath, [cli], { encoding: 'utf8', env: { ...process.env,
      ...config, ...main, MEDIA_EVENT: 'pull_request', GITHUB_OUTPUT: disabled } });
    assert.equal(empty.status, 0, empty.stderr);
    assert.equal(readFileSync(disabled, 'utf8'), 'local=\nshared=\n');
  } finally {
    for (const name of ['outputs', 'disabled']) {
      const file = join(dir, name);
      if (existsSync(file)) unlinkSync(file);
    }
    rmdirSync(dir);
  }
});
