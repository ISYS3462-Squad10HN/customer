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
  }
  const product = { 'app.jar': 'PK io/roomscanner/customer/discovery/Main.class' };
  assert.equal(check('absent', product), 0);
  assert.equal(check('absent', {}), 2);
});

// The repository files that decide what each Testing image must carry.
const web = 'apps/web/src/features/discovery/fixtures/';
const java =
  'services/discovery-service/src/test/java/io/roomscanner/customer/discovery/fixtures/';
const sources = {
  [web + 'markets.tsv']: 'JP-TYO\tTokyo\nJP-ABQ\tAmakusa\n',
  [web + 'branches.tsv']: 'JP-TYO\towner\tDOUBLE_BED\tbranch-1\nJP-TYO\towner\tBUNK_BED\tbranch-2\n',
  [web + 'double.webp']: 'double photo',
  [web + 'twin.webp']: 'twin photo',
  [java + 'FixtureMarkets.java']: 'source',
  [java + 'FixtureProviderPortal.java']: 'source',
  [java + 'FixtureProviderPortalTest.java']: 'source',
};
const classes = 'app/fixtures/io/roomscanner/customer/discovery/fixtures/';
const images = {
  'discovery-service': {
    [classes + 'FixtureMarkets.class']: 'bytecode',
    [classes + 'FixtureProviderPortal.class']: 'bytecode',
    'app/fixtures/markets.tsv': sources[web + 'markets.tsv'],
    'app/fixtures/branches.tsv': sources[web + 'branches.tsv'],
  },
  web: {
    'html/index.html': 'portal',
    'html/assets/index.js': 'x=`JP-TYO\\tTokyo\\nJP-ABQ\\tAmakusa`',
    'html/src/features/discovery/fixtures/double.webp': 'double photo',
    'html/src/features/discovery/fixtures/twin.webp': 'twin photo',
  },
};

function checkImage(name, contents, repository = sources) {
  const inImage = Object.entries(contents).map(([path, content]) => ['image/' + path, content]);
  return check('present', { ...repository, ...Object.fromEntries(inImage) }, {
    target: `roomscanner/${name}:test`,
    docker: 'docker() { case "$1" in create) echo id ;; cp) tar -cf - -C image . ;; esac; }\n',
  });
}

const without = (files, path) =>
  Object.fromEntries(Object.entries(files).filter(([name]) => name !== path));

test('a Testing image needs every fixture of its own component', () => {
  for (const [name, contents] of Object.entries(images)) {
    assert.equal(checkImage(name, contents), 0, name);
    for (const path of Object.keys(contents).filter((file) => file !== 'html/index.html')) {
      assert.equal(checkImage(name, without(contents, path)), 1, `${name} without ${path}`);
      assert.equal(checkImage(name, { ...contents, [path]: '' }), 1, `${name}, empty ${path}`);
    }
  }
});

test("one component's fixtures never satisfy the other", () => {
  assert.equal(checkImage('web', images['discovery-service']), 1);
  assert.equal(checkImage('discovery-service', images.web), 1);
  // No other component may be a fixture image, and an unknown list must not pass.
  assert.notEqual(checkImage('identity-service', images['discovery-service']), 0);
  for (const name of Object.keys(images)) assert.notEqual(checkImage(name, images[name], {}), 0);
});

test('a Testing web bundle needs every sample city', () => {
  assert.equal(checkImage('web', { ...images.web, 'html/assets/index.js': 'Tokyo' }), 1);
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
  // Release publishing skips images with this label, so only the fixture build may add it.
  assert.match(
    ci,
    /\[\[ "\$TESTING_FIXTURE" != true \]\] \|\| labels\+=\(--label io\.roomscanner\.fixture=true\)/,
  );
  assert.equal(ci.split('io.roomscanner.fixture').length - 1, 1);
  // Both images are inspected before they are uploaded.
  assert.equal(ci.split(script).length - 1, 2);
});

test('shared deployment files never configure the provider fixture', () => {
  for (const file of ['compose.dev.yml', 'compose.deploy.yml', 'compose.vm.yml', 'data/kafka.sh'])
    assert.doesNotMatch(read(`infra/${file}`), /pp-fixture|FIXTURE_PROVIDER/, file);
});
