import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { changedPaths, checkGate, gateSummary, select } from './plan.mjs';

test('the shared preview catalogue checks Discovery and web together', () => {
  assert.deepEqual(select(['apps/web/src/features/discovery/fixtures/markets.tsv']), {
    java: [{ name: 'discovery-service', path: 'services/discovery-service', verify: true }],
    web: true, webTests: true, audit: false,
  });
  assert.deepEqual(select(['apps/web/src/features/discovery/fixtures/branches.tsv']), {
    java: [{ name: 'discovery-service', path: 'services/discovery-service', verify: true }],
    web: true, webTests: true, audit: false,
  });
});

test('frontend code verifies the web app without backend jobs', () => {
  assert.deepEqual(select(['apps/web/src/app/App.tsx']), {
    java: [], web: true, webTests: true, audit: false,
  });
});

test('dependency-only and runtime-only changes have different costs', () => {
  assert.equal(select(['apps/web/package-lock.json']).audit, true);
  assert.deepEqual(select(['infra/docker/web.conf']), {
    java: [], web: true, webTests: false, audit: false,
  });
});

test('service changes and combined changes select only touched units', () => {
  assert.deepEqual(select(['services/commerce-service/src/main/java/Order.java']).java, [
    { name: 'commerce-service', path: 'services/commerce-service', verify: true },
  ]);
  const both = select(['apps/web/package.json', 'services/review-service/pom.xml']);
  assert.equal(both.web, true);
  assert.equal(both.audit, true);
  assert.deepEqual(both.java.map(unit => unit.name), ['review-service']);
});

test('changes to an adapter still verify only its owning service', () => {
  const gateway = select(['infra/api-gateway/src/main/resources/application.yml']);
  assert.equal(gateway.java.length, 1);
  assert.equal(gateway.web, false);
  const adapter = select(['services/commerce-service/src/main/java/foo/adapters/out/Payment.java']);
  assert.equal(adapter.java.length, 1);
  assert.deepEqual(adapter.java.map(unit => unit.name), ['commerce-service']);
  assert.equal(adapter.web, false);
});

test('shared inputs select their consumers', () => {
  assert.equal(select(['pom.xml']).java.length, 8);
  assert.equal(select(['pom.xml']).web, false);
  assert.equal(select(['scripts/ci/plan.mjs']).java.length, 8);
  assert.equal(select(['contracts/booking.json']).web, true);
  assert.equal(select(['services/new-service/pom.xml']).java.length, 8);
});

test('base image maintenance repackages modules without backend test runs', () => {
  const plan = select(['infra/docker/service.Dockerfile']);
  assert.equal(plan.java.length, 8);
  assert(plan.java.every(unit => unit.verify === false));
  const mixed = select(['infra/docker/service.Dockerfile', 'services/identity-service/pom.xml']);
  assert.deepEqual(mixed.java.filter(unit => unit.verify).map(unit => unit.name), ['identity-service']);
});

test('docs still get a required result without starting application jobs', () => {
  assert.deepEqual(select(['docs/design/Design-Report.md', 'services/identity-service/CONTEXT.md', 'BOOTSTRAP.md']), {
    java: [], web: false, webTests: false, audit: false,
  });
});

test('the generated root changelog does not select application jobs', () => {
  assert.deepEqual(select(['CHANGELOG.md']), {
    java: [], web: false, webTests: false, audit: false,
  });
  checkGate(select(['CHANGELOG.md']), { plan: 'success', java: 'skipped', web: 'skipped', images: 'skipped' });
  assert.deepEqual(select(['CHANGELOG.md', 'services/commerce-service/pom.xml']), {
    java: [{ name: 'commerce-service', path: 'services/commerce-service', verify: true }],
    web: false, webTests: false, audit: false,
  });
  assert.deepEqual(select(['CHANGELOG.md', 'apps/web/src/app/App.tsx']), select(['apps/web/src/app/App.tsx']));
  assert.deepEqual(select(['CHANGELOG.md', '.github/workflows/main-validation.yml']), select(['.github/workflows/main-validation.yml']));
  assert.equal(select(['unclassified/CHANGELOG.md']).java.length, 8);
  assert.deepEqual(select(['services/identity-service/CHANGELOG.md']), select(['services/identity-service/pom.xml']));
  assert.equal(select(['CHANGELOG.md'], 'full').java.length, 8);
});

test('required gate catches false skips and planner failure', () => {
  const plan = select(['apps/web/src/app/App.tsx']);
  checkGate(plan, { plan: 'success', java: 'skipped', web: 'success', images: 'success' });
  assert.throws(() => checkGate(plan, { plan: 'success', java: 'skipped', web: 'skipped', images: 'success' }), /web/);
  assert.throws(() => checkGate(plan, { plan: 'success', java: 'success', web: 'success', images: 'success' }), /java/);
  assert.throws(() => checkGate(plan, { plan: 'failure' }), /planning/);
});

test('real git diff includes deletion and addition across component boundaries', () => {
  const dir = mkdtempSync(join(tmpdir(), 'roomscanner-ci-'));
  const git = (...args) => execFileSync('git', args, { cwd: dir, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  try {
    git('init', '-q', '-b', 'main');
    git('config', 'user.email', 'ci@example.invalid');
    git('config', 'user.name', 'CI Test');
    const before = 'services/identity-service/old name.java';
    const after = 'apps/web/src/new name.ts';
    mkdirSync(join(dir, 'services/identity-service'), { recursive: true });
    writeFileSync(join(dir, before), 'sample\n');
    git('add', '--', before);
    git('commit', '-qm', 'initial file');
    const base = git('rev-parse', 'HEAD');
    mkdirSync(join(dir, 'apps/web/src'), { recursive: true });
    git('mv', '--', before, after);
    git('commit', '-qm', 'move file');
    assert.deepEqual(changedPaths(base, dir).sort(), [after, before]);
    assert.equal(changedPaths('1'.repeat(40), dir), null);
    assert.equal(changedPaths('0'.repeat(40), dir), null);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('the upper-bound plan contains exactly the deployable Maven reactor modules', () => {
  const pom = readFileSync(new URL('../../pom.xml', import.meta.url), 'utf8');
  const reactor = [...pom.matchAll(/<module>([^<]+)<\/module>/g)].map(match => match[1]).sort();
  const library = 'services/registry-client-security';
  const engagement = 'services/engagement-mtls';
  assert.ok(reactor.includes(library) && reactor.includes(engagement));
  assert.deepEqual(select([], 'full').java.map(unit => unit.path).sort(), reactor.filter(path => path !== library && path !== engagement));
  assert.deepEqual(select([engagement + '/src/main/java/MutualTls.java']).java.map(unit => unit.name).sort(),
    ['event-service', 'notification-service']);
  const affected = select([library + '/src/main/java/RegistryAuthAutoConfiguration.java']).java;
  assert.deepEqual(affected.map(unit => unit.path).sort(), reactor.filter(path => path !== library && path !== engagement && path !== 'infra/service-registry'));
  assert.ok(affected.every(unit => unit.verify));
  assert.deepEqual(affected.filter(unit => unit.registryAuth).map(unit => unit.name), ['api-gateway']);
  assert.ok(!select(['infra/api-gateway/pom.xml']).java[0].registryAuth);
  for (const unit of affected) {
    const clientPom = readFileSync(new URL('../../' + unit.path + '/pom.xml', import.meta.url), 'utf8');
    assert.match(clientPom, /<artifactId>registry-client-security<\/artifactId>/);
  }
});

test('test-stack changes leave automated application jobs unselected', () => {
  for (const file of ['infra/data/postgres.sql', 'infra/compose.watch.yml', 'infra/compose.vm.yml', 'infra/compose.tunnel.yml', 'infra/docker/service.local.Dockerfile', 'performance/portal.k6.js']) {
    const plan = select([file]);
    assert.equal(plan.web, false, file);
    assert.deepEqual(plan.java, [], file);
  }
  checkGate(select(['infra/data/postgres.sql']), {
    plan: 'success', java: 'skipped', web: 'skipped', images: 'skipped',
  });
});

test('notification changes stay scoped to the delivery module', () => {
  assert.deepEqual(select(['services/notification-service/src/main/resources/application.yml']).java, [
    { name: 'notification-service', path: 'services/notification-service', verify: true },
  ]);
});

test('CI summary distinguishes a planned skip from a missing verification', () => {
  const plan = select(['services/discovery-service/pom.xml']);
  const results = { plan: 'success', java: 'failure', web: 'skipped', images: 'skipped' };
  const report = gateSummary(plan, results, { PR_HEAD: 'a'.repeat(40), CI_BASE: '<bad>' });
  assert.match(report, /Java modules \| Run \| failure/);
  assert.match(report, /Frontend checks \| Not selected \| skipped/);
  assert.match(report, /Image scan \| Run \| skipped/);
  assert.match(report, /discovery-service: verify and build image/);
  assert.match(report, /PR head: `a{40}`/);
  assert.doesNotMatch(report, /<bad>/);
  assert.match(gateSummary(null, { plan: 'failure' }, {}), /Unknown \(planner failed\)/);
});
