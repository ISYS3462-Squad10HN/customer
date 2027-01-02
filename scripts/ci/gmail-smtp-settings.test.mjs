import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const fixture = mkdtempSync(join(tmpdir(), 'roomscanner-gmail-smtp-'));
after(() => rmSync(fixture, { recursive: true, force: true }));
copyFileSync(join(root, 'infra/testing-cd/identity.env.example'), join(fixture, '.env.testing-identity'));
// Render-only synthetic fixtures. Never inherit a protected environment or start containers.
const env = Object.fromEntries([
  'PATH', 'Path', 'SystemRoot', 'WINDIR', 'SystemDrive', 'ComSpec', 'PATHEXT',
  'ProgramFiles', 'ProgramFiles(x86)', 'ProgramData', 'TEMP', 'TMP', 'TMPDIR',
].map(name => [name, process.env[name]]).filter(([, value]) => value !== undefined));
writeFileSync(join(fixture, 'config.json'), JSON.stringify(process.platform === 'win32' && env.ProgramFiles
  ? { cliPluginsExtraDirs: [join(env.ProgramFiles, 'Docker', 'Docker', 'resources', 'cli-plugins')] } : {}));
const scopes = {
  testing: {
    base: ['dev', 'demo-memory', 'testing-ingress'].map(name => `infra/compose.${name}.yml`),
    overlay: 'infra/testing-cd/compose.gmail-smtp.yml',
    oauth: 'infra/testing-cd/compose.google-oauth.yml',
    synthetic: 'infra/testing-cd/rs508-mail.compose.yml',
    network: 'gmail-smtp', prefix: 'TESTING_GMAIL_SMTP',
    settings: {
      REGISTRY_PASSWORD: 'fixture-registry',
      IDENTITY_PASSWORD: 'fixture-identity',
      ROOMSCANNER_IDENTITY_ACCESS_KEY: 'fixture-access',
      ROOMSCANNER_IDENTITY_SEALING_KEY: 'fixture-sealing',
      STRIPE_RELAY_ADDRESS: '10.43.0.1',
      TESTING_GOOGLE_BRIDGE_SUBNET: '10.42.0.0/29',
      TESTING_GOOGLE_IDENTITY_IP: '10.42.0.2', TESTING_GOOGLE_ADAPTER_IP: '10.42.0.1',
    },
  },
  production: {
    base: ['dev', 'deploy', 'vm'].map(name => `infra/compose.${name}.yml`),
    overlay: 'infra/compose.production-gmail-smtp.yml',
    oauth: 'infra/compose.production-google-oauth.yml',
    synthetic: 'infra/compose.production-sandbox.yml',
    network: 'gmail-smtp-production', prefix: 'ROOMSCANNER_PRODUCTION_GMAIL_SMTP',
    settings: {
      ROOMSCANNER_VM_PRIVATE_IP: '192.0.2.11',
      ROOMSCANNER_EUREKA_URLS: 'http://registry.example.invalid/eureka/',
      ROOMSCANNER_KAFKA_ADVERTISED_HOST: 'kafka.example.invalid',
      ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET: '10.44.0.0/29',
      ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP: '10.44.0.2', ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP: '10.44.0.1',
    },
  },
};
function values(scope, approved, extra = {}) {
  const { prefix, settings } = scopes[scope];
  return { ...settings, [`${prefix}_BRIDGE_SUBNET`]: approved.subnet,
    [`${prefix}_IDENTITY_IP`]: approved.identity, [`${prefix}_ADAPTER_IP`]: approved.adapter, ...extra };
}
function render(scope, files, settings) {
  const opts = scope === 'testing' ? ['--project-directory', fixture] : ['--env-file', 'infra/.env.dev.example'];
  return spawnSync('docker', ['compose', ...opts, ...files.flatMap(file => ['-f', file]), 'config', '--format', 'json'],
    { cwd: root, encoding: 'utf8', env: { ...env, DOCKER_CONFIG: fixture, ...settings } });
}
function model(scope, files, settings) {
  const result = render(scope, files, settings);
  assert.equal(result.status, 0, result.stderr);
  return JSON.parse(result.stdout);
}
function validate(scope, before, candidate, approved) {
  return spawnSync(process.platform === 'win32' ? 'python' : 'python3', ['scripts/release/gmail_smtp_config.py', scope],
    { cwd: root, input: JSON.stringify({ before, after: candidate, approved }), encoding: 'utf8', env });
}
const testing = { subnet: '10.45.0.0/29', identity: '10.45.0.2', adapter: '10.45.0.1' };
const backendA = { subnet: '10.47.0.0/29', identity: '10.47.0.2', adapter: '10.47.0.1' };
const backendB = { subnet: '10.48.0.0/29', identity: '10.48.0.2', adapter: '10.48.0.1' };

test('ordinary source unchanged; optional Gmail stage is disabled, fixed, and compatible with each OAuth model', () => {
  for (const [scope, approved] of [['testing', testing], ['production', backendA], ['production', backendB]]) {
    const { base, overlay, oauth, network } = scopes[scope];
    const settings = values(scope, approved);
    for (const files of [base, [...base, oauth]]) {
      const before = model(scope, files, settings);
      assert.equal(before.networks[network], undefined);
      const staged = model(scope, [...files, overlay], settings);
      const identity = staged.services['identity-service'];
      assert.equal(identity.environment['roomscanner.identity.mail.enabled'], 'false');
      assert.equal(identity.environment.ROOMSCANNER_IDENTITY_MAIL_ENABLED, 'false');
      assert.equal(identity.environment['roomscanner.identity.mail.host'], 'smtp.gmail.com');
      assert.equal(identity.environment['roomscanner.identity.mail.port'], '587');
      assert.equal(identity.networks[network].interface_name, 'eth5');
      const result = validate(scope, before, staged, approved);
      assert.equal(result.status, 0, result.stderr);
    }
  }
});

test('missing required settings cannot render the disabled stage; ambient enabled input cannot turn it on', () => {
  for (const [scope, approved] of [['testing', testing], ['production', backendA]]) {
    const { base, overlay, prefix } = scopes[scope];
    for (const suffix of ['BRIDGE_SUBNET', 'IDENTITY_IP', 'ADAPTER_IP']) {
      const missing = values(scope, approved);
      delete missing[`${prefix}_${suffix}`];
      const result = render(scope, [...base, overlay], missing);
      assert.notEqual(result.status, 0);
      assert.match(result.stderr, new RegExp(prefix));
    }
    const enabled = values(scope, approved, { ROOMSCANNER_IDENTITY_MAIL_ENABLED: 'true', TESTING_IDENTITY_MAIL_ENABLED: 'true' });
    const staged = model(scope, [...base, overlay], enabled);
    assert.equal(staged.services['identity-service'].environment.ROOMSCANNER_IDENTITY_MAIL_ENABLED, 'false');
    assert.equal(staged.services['identity-service'].environment['roomscanner.identity.mail.enabled'], 'false');
    const unsafeBefore = model(scope, base, enabled);
    unsafeBefore.services['identity-service'].environment['roomscanner.identity.mail.enabled'] = 'true';
    assert.notEqual(validate(scope, unsafeBefore, staged, approved).status, 0);
  }
});

test('synthetic sink or sandbox cannot be the before model of a normal Gmail stage', () => {
  for (const [scope, approved] of [['testing', testing], ['production', backendA]]) {
    const { base, overlay, synthetic } = scopes[scope];
    const settings = values(scope, approved);
    const files = [...base, synthetic];
    const before = model(scope, files, settings);
    const staged = model(scope, [...files, overlay], settings);
    assert.notEqual(validate(scope, before, staged, approved).status, 0);
  }
});

test('transition guard refuses any unrelated, signed-image, route, or mail enablement drift', () => {
  const scope = 'testing', approved = testing;
  const { base, overlay, network } = scopes[scope];
  const settings = values(scope, approved);
  const before = model(scope, base, settings);
  const staged = model(scope, [...base, overlay], settings);
  const mutations = [
    candidate => { candidate.services['identity-service'].image = 'unrelated-image'; },
    candidate => { candidate.services['commerce-service'].extra_hosts.push('smtp.gmail.com=10.45.0.1'); },
    candidate => { candidate.services['identity-service'].environment.ROOMSCANNER_IDENTITY_MAIL_ENABLED = 'true'; },
    candidate => { candidate.services['identity-service'].environment['roomscanner.identity.mail.host'] = 'unrelated.invalid'; },
    candidate => { candidate.services['identity-service'].environment.SPRING_APPLICATION_JSON = '{}'; },
    candidate => { candidate.services['identity-service'].networks[network].interface_name = 'eth0'; },
    candidate => { candidate.services['identity-service'].ports = [{ target: 587, published: '587' }]; },
    candidate => { candidate.networks[network].internal = false; },
    candidate => { candidate.networks[network].driver_opts = { unrelated: 'true' }; },
    candidate => { candidate.services['identity-service'].extra_hosts = ['smtp.gmail.com=10.45.0.3']; },
  ];
  for (const mutate of mutations) {
    const changed = structuredClone(staged);
    mutate(changed);
    assert.notEqual(validate(scope, before, changed, approved).status, 0);
  }
  const oldBridge = structuredClone(before), newBridge = structuredClone(staged);
  const overlap = { ipam: { config: [{ subnet: approved.subnet }] } };
  oldBridge.networks.app = { ...oldBridge.networks.app, ...overlap };
  newBridge.networks.app = { ...newBridge.networks.app, ...overlap };
  assert.notEqual(validate(scope, oldBridge, newBridge, approved).status, 0);
  assert.notEqual(validate(scope, before, staged, backendA).status, 0);
  // An old synthetic truststore or override is still disallowed if a network
  // was removed from the model while its protected configuration stayed behind.
  for (const mutate of [
    candidate => { candidate.services['identity-service'].environment['JAVA_TOOL_OPTIONS'] =
      '-Djavax.net.ssl.trustStore=/etc/roomscanner/mail/ca.p12'; },
    candidate => { candidate.services['identity-service'].environment.SPRING_APPLICATION_JSON =
      '{"roomscanner.identity.mail.enabled":true}'; },
  ]) {
    const staleBefore = structuredClone(before), staleAfter = structuredClone(staged);
    mutate(staleBefore); mutate(staleAfter);
    assert.notEqual(validate(scope, staleBefore, staleAfter, approved).status, 0);
  }
});
