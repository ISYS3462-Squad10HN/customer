import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { selectComponent } from '../ci/plan.mjs';
import { affectsRelease, parseReleaseTag, releaseChange, versionAdvances } from './plan.mjs';

test('a valid component tag selects one CI component', () => {
  const release = parseReleaseTag('commerce-service/v1.4.0');
  assert.deepEqual(release, { component: 'commerce-service', version: 'v1.4.0' });
  assert.deepEqual(selectComponent(release.component), {
    java: [{ name: 'commerce-service', path: 'services/commerce-service', verify: true }],
    web: false, webTests: false, audit: false,
  });
  assert.deepEqual(selectComponent('web'), { java: [], web: true, webTests: true, audit: true });
  for (const tag of ['v1.0.0', 'unknown-service/v1.0.0', 'web/v01.0.0', 'web/v1.0.0-rc.1']) {
    assert.throws(() => parseReleaseTag(tag), /Expected a release tag/);
  }
});

test('release impact includes runtime inputs and skips unrelated modules', () => {
  const onlyCommerce = ['services/commerce-service/src/main/java/Order.java'];
  assert.equal(affectsRelease('commerce-service', onlyCommerce), true);
  assert.equal(affectsRelease('identity-service', onlyCommerce), false);
  assert.equal(affectsRelease('web', onlyCommerce), false);
  assert.equal(affectsRelease('web', ['apps/web/package-lock.json']), true);
  assert.equal(affectsRelease('identity-service', ['pom.xml']), true);
  assert.equal(affectsRelease('web', ['pom.xml']), false);
  assert.equal(affectsRelease('commerce-service', [
    'services/commerce-service/src/test/java/OrderTest.java',
    'infra/compose.deploy.yml',
    'scripts/release/plan.mjs',
    '.github/workflows/ci.yml',
  ]), false);
});

test('component versions must move forward numerically', () => {
  assert.equal(versionAdvances('v1.9.9', 'v1.10.0'), true);
  assert.equal(versionAdvances('v2.0.0', 'v1.10.0'), false);
  assert.equal(versionAdvances('v1.10.0', 'v1.10.0'), false);
});

test('an earlier successful deployment remains the comparison point across skipped releases', () => {
  const root = mkdtempSync(join(tmpdir(), 'roomscanner-release-'));
  const git = (...args) => execFileSync('git', args, { cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  function commit(path, text) {
    const file = join(root, path);
    mkdirSync(dirname(file), { recursive: true });
    writeFileSync(file, text);
    git('add', '.');
    git('commit', '-qm', text);
    return git('rev-parse', 'HEAD');
  }
  try {
    git('init', '-q', '-b', 'main');
    git('config', 'user.email', 'test@example.invalid');
    git('config', 'user.name', 'Release Test');
    const baseline = commit('README.md', 'Initial deployment');
    const skipped = commit('services/commerce-service/src/main/resources/application.yml', 'Commerce change');
    const current = commit('services/review-service/src/main/resources/application.yml', 'Review change');
    assert.equal(releaseChange('commerce-service', baseline, current, root), true);
    assert.equal(releaseChange('commerce-service', skipped, current, root), false);
    assert.equal(releaseChange('identity-service', baseline, current, root), false);
    assert.equal(releaseChange('web', '', current, root), true);
    assert.throws(() => releaseChange('commerce-service', current, baseline, root), /must descend/);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});
