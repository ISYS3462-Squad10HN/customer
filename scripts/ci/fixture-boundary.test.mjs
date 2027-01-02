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
    cities: { 'assets/index.js': 'JP-ABQ\\tAmakusa\\tKumamoto\\t天草市' },
    literalCities: { 'assets/index.js': 'JP-ABQ\tAmakusa\tKumamoto\t天草市' },
    entireFixture: { 'assets/index.js': JSON.stringify(read('apps/web/src/features/discovery/fixtures/markets.tsv')) },
    moved: { 'app.jar': 'PK BOOT-INF/classes/markets.tsv' },
    branches: { 'app.jar': 'PK BOOT-INF/classes/branches.tsv' },
    sharedCities: { 'assets/index.js': 'FR-LYS' },
    sharedHotels: { 'app.jar': 'PK FixturePmsHotel.class' },
  };
  for (const [name, files] of Object.entries(fixtures)) assert.equal(check(files), 1, name);
  assert.equal(check(product), 0);
  // The genuine owner catalogue can contain the same city, not CP fixture metadata.
  const approved = read('apps/web/src/features/regional-events/pp-local-event-city-directory.tsv');
  const projected = read('services/event-service/src/main/resources/local-event-city-directory.tsv');
  assert.equal(check({ 'assets/index.js': JSON.stringify(approved) }), 0);
  assert.equal(check({ 'BOOT-INF/classes/local-event-city-directory.tsv': projected }), 0);
  assert.equal(check({ 'BOOT-INF/classes/pp-local-event-city-directory.tsv': approved }), 0);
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

test('normal Production overlays and service image never import the Testing stand-in', () => {
  const markers = /provider-fixture|(?:pp|pms)-fixture|Fixture(?:DiscoveryApplication|PmsHotel)|TestingProvider|discovery\.fixture\.Dockerfile|DISCOVERY_CATALOGUE_TESTING_MARKETS|VITE_TESTING_MARKETS|FIXTURE_(?:PROVIDER|PMS|BOOKINGS|EVENTS|PAYOUTS)/i;
  for (const path of [
    'infra/compose.dev.yml',
    'infra/compose.deploy.yml',
    'infra/compose.vm.yml',
    'infra/compose.ingress.yml',
    'infra/compose.tunnel.yml',
    'infra/docker/service.Dockerfile',
    'infra/docker/web.Dockerfile',
  ]) {
    assert.doesNotMatch(read(path), markers, path);
  }
  // The ordinary service image installs only the selected packaged application JAR.
  assert.match(read('infra/docker/service.Dockerfile'), /^COPY .*target\/\$\{ARTIFACT\}\.jar app\.jar$/m);
  assert.match(read('infra/docker/service.Dockerfile'), /^ENTRYPOINT \["java", "-jar", "\/app\/app\.jar"\]$/m);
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

test('the PR tests a separately labelled packaged Testing web image while preserving the normal artifact', () => {
  const ci = read('.github/workflows/ci.yml');
  const normal = ci.indexOf('Keep fixtures out of the production web image');
  const candidate = ci.indexOf('Build and verify the candidate Testing web image');
  assert.ok(normal >= 0 && candidate > normal);
  const step = ci.slice(candidate, ci.indexOf('Generate and verify the locked web SBOM', candidate));
  assert.match(step, /github\.event_name == 'pull_request'/);
  assert.match(step, /roomscanner\/web-testing:pr-\$GITHUB_SHA/);
  assert.match(step, /docker build --file infra\/docker\/web\.Dockerfile/);
  assert.match(step, /--label "io\.roomscanner\.fixture=true"/);
  assert.match(step, /check-testing-web-image\.sh "\$image" "\$GITHUB_SHA"/);
  assert.doesNotMatch(step, /docker save|upload-artifact/);
});

test('Google display has separate default-off Testing and validated Production Web release inputs (#20)', () => {
  const ci = read('.github/workflows/ci.yml');
  const step = name => ci.split(`      - name: ${name}`)[1].split('      - name:')[0];
  const selector = step('Select Google sign-in display input');
  assert.match(ci, /production_google_sign_in:\r?\n\s+description: [^\r\n]+\r?\n\s+type: string\r?\n\s+default: ''/);
  for (const [name, context] of [
    ['GOOGLE_EVENT', 'github.event_name'], ['GOOGLE_ACTION', 'github.event.action'],
    ['GOOGLE_REF', 'github.ref'], ['GOOGLE_REF_PROTECTED', 'github.ref_protected'],
    ['GOOGLE_PRERELEASE', 'github.event.release.prerelease'], ['GOOGLE_COMPONENT', 'inputs.component'],
    ['GOOGLE_TESTING_INPUT', 'inputs.testing_discovery_fixture'],
    ['GOOGLE_PRODUCTION_INPUT', 'inputs.production_google_sign_in'],
  ]) assert.ok(selector.includes(name + ': ${{ ' + context + ' }}'));
  assert.ok(selector.includes("GOOGLE_TESTING_SIGN_IN: ${{ inputs.testing_discovery_fixture == true && github.ref == 'refs/heads/main' && github.ref_protected == true && (github.event_name == 'push' || github.event_name == 'workflow_dispatch') && vars.ROOMSCANNER_TESTING_GOOGLE_SIGN_IN || '' }}"));
  assert.match(selector, /if: needs\.plan\.outputs\.web == 'true'/);
  assert.match(selector, /run: node scripts\/ci\/web-google-inputs\.mjs/);
  assert.match(step('Type-check and bundle'), /VITE_SSO_GOOGLE: \$\{\{ steps\.web_google\.outputs\.enabled \}\}/);
  assert.equal(ci.match(/VITE_SSO_GOOGLE/g).length, 1);
  assert.doesNotMatch(ci, /ROOMSCANNER_PRODUCTION_GOOGLE_SIGN_IN/);
  const main = read('.github/workflows/main-validation.yml');
  assert.match(main, /testing_discovery_fixture: true/);
  assert.doesNotMatch(main, /production_google_sign_in|ROOMSCANNER_PRODUCTION_GOOGLE_SIGN_IN/);
  const release = read('.github/workflows/release.yml');
  assert.match(release, /if: github\.event\.release\.prerelease == false/);
  assert.match(release, /needs: identify\r?\n\s+uses: \.\/\.github\/workflows\/ci\.yml/);
  assert.match(release, /production_google_sign_in: \$\{\{ needs\.identify\.outputs\.component == 'web' && vars\.ROOMSCANNER_PRODUCTION_GOOGLE_SIGN_IN \|\| '' \}\}/);
  assert.doesNotMatch(release, /vars\.ROOMSCANNER_PRODUCTION_GOOGLE_SIGN_IN\s*==/);
  assert.doesNotMatch(release, /testing_discovery_fixture|VITE_SSO_GOOGLE|ROOMSCANNER_TESTING_GOOGLE_SIGN_IN/);
});

test('Testing web image check requires its label, exact revision, and both baked catalogue markers', () => {
  const script = read('scripts/ci/check-testing-web-image.sh');
  const sha = 'a'.repeat(40);
  for (const [label, revision, catalogue, expected] of [
    ['true', sha, 'both', 0],
    ['', sha, 'both', 1],
    ['true', 'b'.repeat(40), 'both', 1],
    ['true', sha, 'pp-only', 1],
    ['true', sha, 'pms-only', 1],
    ['true', sha, 'registered-pp-plus-pms', 1],
  ]) {
    const docker = `docker() {
      case "$*" in
        *io.roomscanner.fixture*) echo '${label}' ;;
        *org.opencontainers.image.revision*) echo '${revision}' ;;
        run*) [[ "$*" == *"--network none"* && "$*" == *"JP-ABQ"* && "$*" == *"Kumamoto"* && "$*" == *"FR-LYS"* && '${catalogue}' == both ]] ;;
        *) return 3 ;;
      esac
    }
`;
    assert.equal(spawnSync('bash', ['-s', '--', 'roomscanner/web-testing:pr-test', sha],
      { input: docker + script }).status, expected);
  }
});
