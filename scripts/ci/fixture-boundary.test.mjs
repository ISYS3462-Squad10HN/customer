import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';

const root = new URL('../../', import.meta.url);
const read = (path) => readFileSync(new URL(path, root), 'utf8');

function check(files, { target = '.', docker = '' } = {}) {
  const folder = mkdtempSync(join(tmpdir(), 'fixture-boundary-'));
  try {
    for (const [name, content] of Object.entries(files)) {
      mkdirSync(dirname(join(folder, name)), { recursive: true });
      writeFileSync(join(folder, name), content);
    }
    // Run inside the folder so Windows drive letters never reach tar.
    const input = docker + read('scripts/ci/check-fixture-boundary.sh');
    return spawnSync('bash', ['-s', '--', target], { cwd: folder, input }).status;
  } finally {
    rmSync(folder, { recursive: true, force: true });
  }
}

const product = { 'app.jar': 'PK io/roomscanner/customer/discovery/Main.class' };

test('finds fixture classes and data, and refuses to pass on nothing', () => {
  const fixtures = {
    class: { 'app.jar': 'PK io/roomscanner/customer/discovery/fixtures/TestingProvider.class' },
    cities: { 'assets/index.js': 'JP-AAB\tAmakusa' },
    moved: { 'app.jar': 'PK BOOT-INF/classes/markets.tsv' },
  };
  for (const [name, files] of Object.entries(fixtures)) assert.equal(check(files), 1, name);
  assert.equal(check(product), 0);
  assert.equal(check({}), 2);
});

test('refuses an image that is labelled as a fixture', () => {
  const image = (label) => ({
    target: 'roomscanner/discovery-service:test',
    docker: `docker() { case "$1" in create) echo id ;; inspect) echo '${label}' ;; cp) tar -cf - . ;; esac; }\n`,
  });
  assert.equal(check(product, image('true')), 1);
  assert.equal(check(product, image('')), 0);
});

test('every image is checked before upload, except the Testing Discovery image', () => {
  const ci = read('.github/workflows/ci.yml');
  const calls = ci.match(/^.*check-fixture-boundary\.sh.*$/gm);
  assert.equal(calls?.length, 2);
  for (const call of calls) {
    const next = ci.slice(ci.indexOf(call)).match(/uses: actions\/upload-artifact[^]*?path: [^]*?\.(tar\.gz|xml|bom\.json)/);
    assert.equal(next?.[1], 'tar.gz', 'the check runs just before the image upload');
  }
  assert.match(ci, /if: \$\{\{ !\(inputs\.testing_discovery_fixture && matrix\.name == 'discovery-service'\) \}\}\r?\n\s+run: bash scripts\/ci\/check-fixture-boundary/);
});
