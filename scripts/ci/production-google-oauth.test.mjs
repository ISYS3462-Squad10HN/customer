import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const fixture = mkdtempSync(join(tmpdir(), 'roomscanner-production-google-'));
after(() => rmSync(fixture, { recursive: true, force: true }));
// Render only with synthetic settings, without actual service state or credentials.
const os = Object.fromEntries([
  'PATH', 'Path', 'SystemRoot', 'WINDIR', 'SystemDrive', 'ComSpec', 'PATHEXT',
  'ProgramFiles', 'ProgramFiles(x86)', 'ProgramData', 'TEMP', 'TMP', 'TMPDIR',
].map(name => [name, process.env[name]]).filter(([, value]) => value !== undefined));
const dockerConfig = process.platform === 'win32' && os.ProgramFiles
  ? { cliPluginsExtraDirs: [join(os.ProgramFiles, 'Docker', 'Docker', 'resources', 'cli-plugins')] }
  : {};
writeFileSync(join(fixture, 'config.json'), JSON.stringify(dockerConfig));
const base = ['dev', 'deploy', 'vm'].map(name => `infra/compose.${name}.yml`);
const overlay = 'infra/compose.production-google-oauth.yml';
const settings = {
  ROOMSCANNER_VM_PRIVATE_IP: '192.0.2.11',
  ROOMSCANNER_EUREKA_URLS: 'http://registry.example.invalid/eureka/',
  ROOMSCANNER_KAFKA_ADVERTISED_HOST: 'kafka.example.invalid',
  ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET: '10.44.0.0/29',
  ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP: '10.44.0.2',
  ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP: '10.44.0.1',
};
function render(files, values = settings, raw = '', overrides = {}) {
  const envFile = join(fixture, 'vm.env');
  writeFileSync(envFile, Object.entries(values).map(([key, value]) => `${key}=${value}\n`).join('') + raw);
  return spawnSync('docker', ['compose', '--env-file', 'infra/.env.dev.example', '--env-file', envFile,
    ...files.flatMap(file => ['-f', file]), 'config', '--format', 'json'],
  { cwd: root, encoding: 'utf8', env: { ...os, DOCKER_CONFIG: fixture, ...overrides } });
}
function model(files, values) {
  const result = render(files, values);
  assert.equal(result.status, 0, result.stderr);
  return JSON.parse(result.stdout);
}

test('ordinary Production is unchanged without explicit Google overlay', () => {
  const ordinary = model(base);
  assert.equal(ordinary.networks['google-oauth-production'], undefined);
  assert.equal(ordinary.services['identity-service'].extra_hosts, undefined);
  assert.equal(ordinary.services['identity-service'].environment['roomscanner.identity.sso.enabled'], 'false');
});

test('staging either backend bridge only changes the Identity network and mapping without enabling SSO', () => {
  const ordinary = model(base);
  for (const addresses of [settings, { ...settings, ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET: '10.46.0.0/29',
    ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP: '10.46.0.2', ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP: '10.46.0.1' }]) {
    const installed = model([...base, overlay], addresses);
    const identity = installed.services['identity-service'];
    assert.deepEqual(identity, {
      ...ordinary.services['identity-service'],
      networks: { ...ordinary.services['identity-service'].networks,
        'google-oauth-production': { interface_name: 'eth4', ipv4_address: addresses.ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP } },
      extra_hosts: [`oauth2.googleapis.com=${addresses.ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP}`],
    });
    assert.deepEqual(installed.services, { ...ordinary.services, 'identity-service': identity });
    const network = installed.networks['google-oauth-production'];
    assert.equal(network.internal, true);
    assert.equal(network.external ?? false, false);
    assert.equal(network.enable_ipv6 ?? false, false);
    assert.deepEqual(network.ipam.config, [{ subnet: addresses.ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET,
      gateway: addresses.ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP }]);
    assert.deepEqual(installed.networks, { ...ordinary.networks, 'google-oauth-production': network });
    const guard = spawnSync(process.platform === 'win32' ? 'python' : 'python3', [
      'scripts/release/production_google_oauth_config.py', addresses.ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET,
      addresses.ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP, addresses.ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP,
    ], { cwd: root, input: JSON.stringify(installed), encoding: 'utf8', env: os });
    assert.equal(guard.status, 0, guard.stderr);
  }
});

test('Google disabled transition preserves an independently validated Gmail staging model on either backend', () => {
  const gmailOverlay = 'infra/compose.production-gmail-smtp.yml';
  for (const [backend, googleSubnet, googleWorkload, googleAdapter, gmailSubnet, gmailWorkload, gmailAdapter] of [
    ['192.0.2.11', '10.44.0.0/29', '10.44.0.2', '10.44.0.1', '10.47.0.0/29', '10.47.0.2', '10.47.0.1'],
    ['192.0.2.12', '10.46.0.0/29', '10.46.0.2', '10.46.0.1', '10.48.0.0/29', '10.48.0.2', '10.48.0.1'],
  ]) {
    const values = { ...settings, ROOMSCANNER_VM_PRIVATE_IP: backend,
      ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET: googleSubnet,
      ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP: googleWorkload,
      ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP: googleAdapter,
      ROOMSCANNER_PRODUCTION_GMAIL_SMTP_BRIDGE_SUBNET: gmailSubnet,
      ROOMSCANNER_PRODUCTION_GMAIL_SMTP_IDENTITY_IP: gmailWorkload,
      ROOMSCANNER_PRODUCTION_GMAIL_SMTP_ADAPTER_IP: gmailAdapter,
    };
    const ordinary = model(base, values);
    const stagedMail = model([...base, gmailOverlay], values);
    const approved = { subnet: googleSubnet, identity: googleWorkload, adapter: googleAdapter };
    const proof = { before: ordinary, approved: { subnet: gmailSubnet, identity: gmailWorkload, adapter: gmailAdapter } };
    for (const [before, after, gmail] of [
      [ordinary, model([...base, overlay], values), null],
      [stagedMail, model([...base, gmailOverlay, overlay], values), proof],
    ]) {
      const guard = spawnSync(process.platform === 'win32' ? 'python' : 'python3', [
        'scripts/release/production_google_oauth_config.py', '--disabled-transition',
      ], { cwd: root, input: JSON.stringify({ before, after, approved, gmail }), encoding: 'utf8', env: os });
      assert.equal(guard.status, 0, guard.stderr);
      assert.equal(after.services['identity-service'].environment['roomscanner.identity.sso.enabled'], 'false');
      assert.equal(after.services['identity-service'].environment['roomscanner.identity.mail.enabled'], 'false');
    }
  }
});

test('temporary Production sandbox does not receive a staged normal-mode Google client or path', () => {
  const values = { ...settings, ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED: 'true', ROOMSCANNER_IDENTITY_SSO_ENABLED: 'true',
    ROOMSCANNER_IDENTITY_GOOGLE_CLIENT_ID: 'fixture', ROOMSCANNER_IDENTITY_GOOGLE_CLIENT_SECRET: 'fixture-not-a-secret',
    ROOMSCANNER_IDENTITY_GOOGLE_REDIRECT_URI: 'https://example.invalid/sign-in/complete' };
  const sandbox = model([...base, 'infra/compose.production-sandbox.yml'], values);
  const env = sandbox.services['identity-service'].environment;
  assert.equal(env['roomscanner.identity.sso.enabled'], 'false');
  for (const key of ['client-id', 'client-secret', 'redirect-uri']) assert.equal(env[`roomscanner.identity.sso.google.${key}`], '');
  assert.equal(sandbox.networks['google-oauth-production'], undefined);
  assert.equal(sandbox.services['identity-service'].extra_hosts, undefined);
});

// The native shell fixture separately proves that every actual Compose call receives this sole
// forced Identity setting. Here exercise Compose's actual dotenv precedence, without reporting
// the rendered environment or any protected values, for both backend models and the sandbox.
test('native forced SSO remains false in effective normal and sandbox Compose despite alternate dotenv spellings', () => {
  const candidates = [
    'ROOMSCANNER_IDENTITY_SSO_ENABLED=true\n',
    'export ROOMSCANNER_IDENTITY_SSO_ENABLED=true\n',
    'ROOMSCANNER_IDENTITY_SSO_ENABLED = "true"\n',
    'ROOMSCANNER_IDENTITY_SSO_ENABLED=false\nROOMSCANNER_IDENTITY_SSO_ENABLED=true\n',
  ];
  const key = 'roomscanner.identity.sso.enabled';
  const forceOff = { ROOMSCANNER_IDENTITY_SSO_ENABLED: 'false' };
  for (const [index, raw] of candidates.entries()) {
    // Prove the fixture would actually enable the normal model in the absence of native enforcement.
    const unforced = render(base, settings, raw);
    assert.equal(unforced.status, 0, `synthetic dotenv fixture ${index} must render`);
    assert.equal(JSON.parse(unforced.stdout).services['identity-service'].environment[key], 'true');
    for (const ip of ['192.0.2.11', '192.0.2.12']) {
      const vm = { ...settings, ROOMSCANNER_VM_PRIVATE_IP: ip };
      for (const files of [base, [...base, 'infra/compose.production-sandbox.yml']]) {
        const protectedRender = render(files, vm, raw, forceOff);
        assert.equal(protectedRender.status, 0, 'synthetic protected Compose must render');
        const identity = JSON.parse(protectedRender.stdout).services['identity-service'];
        assert.equal(identity.environment[key], 'false', 'effective Identity SSO must stay disabled');
      }
    }
  }
});

test('the optional overlay cannot render with an absent required bridge setting', () => {
  for (const key of ['ROOMSCANNER_PRODUCTION_GOOGLE_BRIDGE_SUBNET', 'ROOMSCANNER_PRODUCTION_GOOGLE_IDENTITY_IP',
    'ROOMSCANNER_PRODUCTION_GOOGLE_ADAPTER_IP']) {
    const absent = { ...settings }; delete absent[key];
    const result = render([...base, overlay], absent);
    assert.notEqual(result.status, 0, key);
    assert.match(result.stderr, new RegExp(key));
  }
});
