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


test('unchanged Spring alias or configuration carriers cannot invalidate disabled normal source proof', () => {
  for (const [scope, approved] of [['testing', testing], ['production', backendA]]) {
    const { base, overlay } = scopes[scope];
    const settings = values(scope, approved);
    const before = model(scope, base, settings);
    const staged = model(scope, [...base, overlay], settings);
    // An override present *before* the transition must not evade exact
    // before/after equality. These are synthetic model values only.
    const aliases = [
      ['spring.application.json', '{"roomscanner":{"identity":{"mail":{"enabled":true}}}}'],
      ['SPRING_APPLICATION_JSON', ''],
      ['Spring.Application.Json', '{}'],
      ['spring_application_json', '{}'],
      ['roomscanner_identity_mail_enabled', 'true'],
      ['ROOMSCANNER.IDENTITY.MAIL.ENABLED', 'true'],
      ['ROOMSCANNER_IDENTITY_MAILENABLED', 'true'],
      ['RoomScanner.Identity.Mail.Enabled', 'false'],
      ['roomscanner_identity_mail_host', 'other.example.invalid'],
      ['roomscanner_identity_mail_port', '1234'],
      ['roomscanner_identity_sandbox_only', 'true'],
      ['ROOMSCANNER_IDENTITY_SANDBOXONLY', 'true'],
      ['roomscanner.identity.sandboxonly', 'true'],
      ['ROOMSCANNER_IDENTITY_SANDBOX_EMAILS', 'fixture@example.invalid'],
      ['SPRING_CONFIG_ADDITIONAL_LOCATION', 'file:/synthetic/config.yml'],
      ['spring.config.import', 'optional:file:/synthetic/config.yml'],
      ['spring_config_location', 'file:/synthetic/'],
      ['spring.profiles.include', 'other-fixture'],
      ['spring.profiles.active', 'other-fixture'],
      ['spring.cloud.bootstrap.enabled', 'true'],
      ['JAVA_TOOL_OPTIONS', '-Dspring.application.json={}'],
      ['JDK_JAVA_OPTIONS', '-Droomscanner.identity.mail.enabled=true'],
      ['_JAVA_OPTIONS', '@fixture-options'],
      ['java_tool_options', '-Xmx256m'],
    ];
    for (const [key, value] of aliases) {
      const prior = structuredClone(before), next = structuredClone(staged);
      prior.services['identity-service'].environment[key] = value;
      next.services['identity-service'].environment[key] = value;
      assert.notEqual(validate(scope, prior, next, approved).status, 0, key);
    }
    for (const override of [
      identity => { identity.command = ['--spring.application.json={}']; },
      identity => { identity.entrypoint = ['synthetic-entrypoint']; },
      identity => { identity.working_dir = '/synthetic'; },
      identity => { identity.volumes.push({ type: 'bind', target: '/app/config', source: '/synthetic', read_only: true }); },
      identity => { identity.configs = [{ source: 'synthetic', target: '/app/application.yml' }]; },
    ]) {
      const prior = structuredClone(before), next = structuredClone(staged);
      override(prior.services['identity-service']); override(next.services['identity-service']);
      assert.notEqual(validate(scope, prior, next, approved).status, 0);
    }
    // Ordinary sender/portal origins, unrelated standard Spring settings
    // and reviewed Java memory tuning remain unchanged and admissible.
    for (const candidate of [before, staged]) {
      Object.assign(candidate.services['identity-service'].environment, {
        'roomscanner.identity.mail.portal-origin': 'https://portal.example.invalid',
        'roomscanner.identity.mail.client-hostname': 'mail.example.invalid',
        SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT: '3000',
        JAVA_TOOL_OPTIONS: '-Xms24m -Xmx256m -XX:+UseSerialGC -XX:ActiveProcessorCount=1',
      });
    }
    assert.equal(validate(scope, before, staged, approved).status, 0);
  }
});


function validateActivation(scope, base, disabled, enabled, approved) {
  // Import the future protected caller's render proof, not a live command.
  return spawnSync(process.platform === 'win32' ? 'python' : 'python3', [
    '-B', '-c', [
      'import json, sys',
      'sys.path.insert(0, "scripts/release")',
      'from gmail_smtp_config import validate_activation_pair',
      'data = json.load(sys.stdin)',
      'try:',
      '    validate_activation_pair(data["base"], data["disabled"], data["enabled"], sys.argv[1], data["approved"])',
      'except (KeyError, TypeError, ValueError, AttributeError):',
      '    raise SystemExit(1) from None',
    ].join('\n'), scope,
  ], { cwd: root, env, encoding: 'utf8', input: JSON.stringify({ base, disabled, enabled, approved }) });
}
const senderFields = {
  'roomscanner.identity.mail.client-hostname': 'mailer.example.invalid',
  'roomscanner.identity.mail.from': 'fixture@example.invalid',
  'roomscanner.identity.mail.portal-origin': 'https://portal.example.invalid',
};
const enableOverride = join(fixture, 'synthetic-mail-selection.json');
writeFileSync(enableOverride, JSON.stringify({ services: { 'identity-service': { environment: {
  'roomscanner.identity.mail.enabled': 'true', ROOMSCANNER_IDENTITY_MAIL_ENABLED: 'true',
} } } }));

test('later protected selection enables only the existing mail switch when the complete approved sender is staged', () => {
  for (const [scope, approved] of [['testing', testing], ['production', backendA], ['production', backendB]]) {
    const { base, overlay, oauth } = scopes[scope];
    const keys = scope === 'testing'
      ? ['roomscanner.identity.mail.username', 'roomscanner.identity.mail.password']
      : ['ROOMSCANNER_IDENTITY_MAIL_USERNAME', 'ROOMSCANNER_IDENTITY_MAIL_PASSWORD'];
    const sender = join(fixture, `synthetic-sender-${scope}.json`);
    writeFileSync(sender, JSON.stringify({ services: { 'identity-service': { environment: {
      ...senderFields, [keys[0]]: 'fixture-user', [keys[1]]: 'fixture-not-a-password',
    } } } }));
    for (const files of [[...base, sender], [...base, oauth, sender]]) {
      const settings = values(scope, approved);
      const ordinary = model(scope, files, settings);
      const disabled = model(scope, [...files, overlay], settings);
      const selectionFile = scope === 'testing' ? 'infra/testing-cd/compose.gmail-smtp-active.yml' : enableOverride;
      const enabled = model(scope, [...files, overlay, selectionFile], settings);
      assert.equal(validate(scope, ordinary, disabled, approved).status, 0);
      assert.notEqual(validate(scope, ordinary, enabled, approved).status, 0);
      assert.equal(validateActivation(scope, ordinary, disabled, enabled, approved).status, 0);
      // The same complete approved pair may prove exact restoration; no
      // credentials are inferred from environment or regenerated by the guard.
      assert.equal(validateActivation(scope, ordinary, structuredClone(disabled), enabled, approved).status, 0);
      const wrong = structuredClone(disabled);
      wrong.services['identity-service'].environment['roomscanner.identity.mail.from'] = 'other@example.invalid';
      assert.notEqual(validateActivation(scope, ordinary, wrong, enabled, approved).status, 0);
    }
  }
});

test('missing sender or ambiguous auth stays disabled; active selection cannot introduce unrelated configuration', () => {
  const scope = 'testing', approved = testing, { base, overlay } = scopes[scope];
  const settings = values(scope, approved);
  const sender = join(fixture, 'synthetic-complete-sender.json');
  const complete = {
    ...senderFields, 'roomscanner.identity.mail.username': 'fixture-user',
    'roomscanner.identity.mail.password': 'fixture-not-a-password',
  };
  writeFileSync(sender, JSON.stringify({ services: { 'identity-service': { environment: complete } } }));
  const ordinary = model(scope, [...base, sender], settings);
  const disabled = model(scope, [...base, sender, overlay], settings);
  const enabled = model(scope, [...base, sender, overlay, 'infra/testing-cd/compose.gmail-smtp-active.yml'], settings);
  for (const key of Object.keys(complete)) {
    for (const value of [undefined, '', '  ']) {
      const [oldModel, stage, active] = [ordinary, disabled, enabled].map(item => structuredClone(item));
      for (const item of [oldModel, stage, active]) {
        const vars = item.services['identity-service'].environment;
        if (value === undefined) delete vars[key];
        else vars[key] = value;
      }
      // No sender prerequisite changes disabled-stage compatibility.
      assert.equal(validate(scope, oldModel, stage, approved).status, 0);
      assert.notEqual(validateActivation(scope, oldModel, stage, active, approved).status, 0, key);
    }
  }
  for (const [key, value] of [
    ['ROOMSCANNER_IDENTITY_MAIL_PASSWORD', 'different-fixture'],
    ['roomscanner_identity_mail_password', 'fixture-not-a-password'],
    ['ROOMSCANNER.IDENTITY.MAIL.USERNAME', 'fixture-user'],
  ]) {
    const [oldModel, stage, active] = [ordinary, disabled, enabled].map(item => structuredClone(item));
    for (const item of [oldModel, stage, active]) item.services['identity-service'].environment[key] = value;
    assert.notEqual(validateActivation(scope, oldModel, stage, active, approved).status, 0, key);
  }
  const mutations = [
    active => { active.services['identity-service'].environment.ROOMSCANNER_IDENTITY_MAIL_ENABLED = 'false'; },
    active => { delete active.services['identity-service'].environment.ROOMSCANNER_IDENTITY_MAIL_ENABLED; },
    active => { active.services['identity-service'].environment['roomscanner.identity.mail.password'] = 'different-fixture'; },
    active => { active.services['identity-service'].environment['roomscanner.identity.mail.portal-origin'] = 'https://other.example.invalid'; },
    active => { active.services['identity-service'].image = 'unrelated-image'; },
    active => { active.services['identity-service'].extra_hosts = []; },
    active => { active.services['commerce-service'].environment.SYNTHETIC_ALTERATION = 'true'; },
  ];
  for (const mutate of mutations) {
    const active = structuredClone(enabled);
    mutate(active);
    const result = validateActivation(scope, ordinary, disabled, active, approved);
    assert.notEqual(result.status, 0);
    assert.equal(result.stdout, '');
    assert.equal(result.stderr, '');
  }
});
