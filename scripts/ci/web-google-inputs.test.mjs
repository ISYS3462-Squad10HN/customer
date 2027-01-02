import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, rmdirSync, unlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { googleSignInEnabled } from './web-google-inputs.mjs';

const testing = {
  GOOGLE_EVENT: 'push', GOOGLE_REF: 'refs/heads/main', GOOGLE_REF_PROTECTED: 'true',
  GOOGLE_TESTING_INPUT: 'true', GOOGLE_PRODUCTION_INPUT: 'false', GOOGLE_TESTING_SIGN_IN: 'true',
};
const release = {
  GOOGLE_EVENT: 'release', GOOGLE_ACTION: 'published', GOOGLE_PRERELEASE: 'false',
  GOOGLE_REF: 'refs/tags/web/v1.2.3', GOOGLE_COMPONENT: 'web',
  GOOGLE_TESTING_INPUT: 'false', GOOGLE_PRODUCTION_INPUT: 'true',
};

test('the existing Testing opt-in stays restricted to protected-main Testing builds', () => {
  assert.equal(googleSignInEnabled(testing), true);
  assert.equal(googleSignInEnabled({ ...testing, GOOGLE_EVENT: 'workflow_dispatch' }), true);
  for (const invalid of [
    { GOOGLE_TESTING_SIGN_IN: '' }, { GOOGLE_TESTING_SIGN_IN: 'TRUE' },
    { GOOGLE_REF: 'refs/heads/feature' }, { GOOGLE_REF_PROTECTED: 'false' },
    { GOOGLE_EVENT: 'pull_request' }, { GOOGLE_EVENT: 'schedule' },
    { GOOGLE_EVENT: 'release' }, { GOOGLE_TESTING_INPUT: 'false' },
  ]) assert.equal(googleSignInEnabled({ ...testing, ...invalid }), false);
});

test('only a published normal web component release can select its Production input', () => {
  assert.equal(googleSignInEnabled(release), true);
  for (const invalid of [
    { GOOGLE_PRODUCTION_INPUT: '' }, { GOOGLE_PRODUCTION_INPUT: 'false' }, { GOOGLE_PRODUCTION_INPUT: 'TRUE' },
    { GOOGLE_PRODUCTION_INPUT: 'True' }, { GOOGLE_PRODUCTION_INPUT: ' true' },
    { GOOGLE_PRODUCTION_INPUT: 'true ' }, { GOOGLE_PRODUCTION_INPUT: '1' }, { GOOGLE_PRODUCTION_INPUT: undefined },
    { GOOGLE_EVENT: 'pull_request' }, { GOOGLE_EVENT: 'push' }, { GOOGLE_EVENT: 'workflow_dispatch' },
    { GOOGLE_ACTION: 'created' }, { GOOGLE_PRERELEASE: '' }, { GOOGLE_PRERELEASE: 'true' },
    { GOOGLE_REF: 'refs/tags/identity-service/v1.2.3' }, { GOOGLE_REF: 'refs/tags/web/v01.2.3' },
    { GOOGLE_REF: 'refs/tags/web/v1.2.3-rc1' }, { GOOGLE_COMPONENT: 'identity-service' },
    { GOOGLE_TESTING_INPUT: 'true' }, { GOOGLE_TESTING_INPUT: undefined },
  ]) assert.equal(googleSignInEnabled({ ...release, ...invalid }), false);
});

test('default-off, cross-environment flags and incompatible requests cannot enable display', () => {
  assert.equal(googleSignInEnabled({}), false);
  assert.equal(googleSignInEnabled({ ...testing, GOOGLE_TESTING_SIGN_IN: 'false', GOOGLE_PRODUCTION_INPUT: 'true' }), false);
  assert.equal(googleSignInEnabled({ ...testing, GOOGLE_PRODUCTION_INPUT: 'true' }), false);
  assert.equal(googleSignInEnabled({ ...release, GOOGLE_TESTING_SIGN_IN: 'true', GOOGLE_PRODUCTION_INPUT: 'false' }), false);
  assert.equal(googleSignInEnabled({ ...release, GOOGLE_TESTING_SIGN_IN: 'true', GOOGLE_TESTING_INPUT: 'true' }), false);
});

test('the selector writes only a literal display boolean, no configured value or backend request', () => {
  const dir = mkdtempSync(join(tmpdir(), 'room-google-ci-'));
  try {
    const cli = fileURLToPath(new URL('./web-google-inputs.mjs', import.meta.url));
    for (const [name, input, expected] of [
      ['production', release, 'true'], ['testing', testing, 'true'],
      ['off', { ...release, GOOGLE_PRODUCTION_INPUT: '', GOOGLE_TESTING_SIGN_IN: 'unexpected' }, 'false'],
      ['malformed', { ...release, GOOGLE_PRODUCTION_INPUT: 'TRUE' }, 'false'],
    ]) {
      const output = join(dir, name);
      const result = spawnSync(process.execPath, [cli], { encoding: 'utf8', env: { ...process.env, ...input, GITHUB_OUTPUT: output } });
      assert.equal(result.status, 0, result.stderr);
      assert.equal(result.stdout, '');
      assert.equal(readFileSync(output, 'utf8'), `enabled=${expected}\n`);
    }
  } finally {
    for (const name of ['production', 'testing', 'off', 'malformed']) {
      const file = join(dir, name);
      if (existsSync(file)) unlinkSync(file);
    }
    rmdirSync(dir);
  }
});
