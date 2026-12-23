import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';

const root = new URL('../../', import.meta.url);
const read = (path) => readFileSync(new URL(path, root), 'utf8');
const script = 'scripts/ci/check-fixture-boundary.sh';

function check(expected, files, { target = '.', docker = '' } = {}) {
  const folder = mkdtempSync(join(tmpdir(), 'fixture-boundary-'));
  try {
    for (const [name, content] of Object.entries(files)) {
      mkdirSync(dirname(join(folder, name)), { recursive: true });
      writeFileSync(join(folder, name), content);
    }
    // Run inside the folder so Windows drive letters never reach tar.
    const input = docker + read(script);
    return spawnSync('bash', ['-s', '--', expected, target], { cwd: folder, input }).status;
  } finally {
    rmSync(folder, { recursive: true, force: true });
  }
}

test('finds fixture classes, city data and photos, and refuses to pass on nothing', () => {
  const fixtures = {
    class: { 'app.jar': 'PK io/roomscanner/customer/discovery/fixtures/FixtureMarkets.class' },
    cities: { 'assets/index.js': 'JP-AAB\tAmakusa' },
    photo: { 'src/features/discovery/fixtures/double.webp': 'image' },
    moved: { 'app.jar': 'PK BOOT-INF/classes/markets.tsv' },
  };
  for (const [name, files] of Object.entries(fixtures)) {
    assert.equal(check('absent', files), 1, name);
    assert.equal(check('present', files), 0, name);
  }
  const product = { 'app.jar': 'PK io/roomscanner/customer/discovery/Main.class' };
  assert.equal(check('absent', product), 0);
  assert.equal(check('present', product), 1);
  assert.equal(check('absent', {}), 2);
});

test('fails when Docker reports an error, even if it copied some files', () => {
  const files = { 'index.html': 'product page' };
  const image = (result) => ({
    target: 'roomscanner/web:test',
    docker: `docker() { case "$1" in create) echo id ;; cp) tar -cf - .; return ${result} ;; esac; }\n`,
  });
  assert.equal(check('absent', files, image(0)), 0);
  assert.notEqual(check('absent', files, image(1)), 0);
});

test('only main validation can request the Testing fixtures', () => {
  const ci = read('.github/workflows/ci.yml');
  assert.match(ci, /testing_discovery_fixture:[\s\S]*?default: false/);
  assert.match(read('.github/workflows/main-validation.yml'), /testing_discovery_fixture: true/);
  assert.doesNotMatch(
    read('.github/workflows/release.yml'),
    /testing_discovery_fixture|WEB_TESTING_FIXTURES/,
  );
  // The Discovery image and the web bundle each refuse a release or another branch.
  const guard = '[[ "$GITHUB_REF" == refs/heads/main && "$GITHUB_EVENT_NAME" != release ]]';
  assert.equal(ci.split(guard).length - 1, 2);
  // Both images are inspected before they are uploaded.
  assert.equal(ci.split(script).length - 1, 2);
});

test('shared deployment files never configure the provider fixture', () => {
  for (const file of ['compose.dev.yml', 'compose.deploy.yml', 'compose.vm.yml', 'data/kafka.sh'])
    assert.doesNotMatch(read(`infra/${file}`), /pp-fixture|FIXTURE_PROVIDER/, file);
});
