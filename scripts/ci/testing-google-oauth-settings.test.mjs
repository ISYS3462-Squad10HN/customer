import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const fixture = mkdtempSync(join(tmpdir(), 'roomscanner-google-'));
after(() => rmSync(fixture, { recursive: true }));
copyFileSync(join(root, 'infra/testing-cd/identity.env.example'), join(fixture, '.env.testing-identity'));

// Compose rendering only. Never inherit deployment credentials or invoke workloads.
const os = Object.fromEntries([
  'PATH', 'Path', 'SystemRoot', 'WINDIR', 'SystemDrive', 'ComSpec', 'PATHEXT',
  'ProgramFiles', 'ProgramFiles(x86)', 'ProgramData', 'TEMP', 'TMP', 'TMPDIR',
].map(name => [name, process.env[name]]).filter(([, value]) => value !== undefined));
const dockerConfig = process.platform === 'win32' && os.ProgramFiles
  ? { cliPluginsExtraDirs: [join(os.ProgramFiles, 'Docker', 'Docker', 'resources', 'cli-plugins')] }
  : {};
writeFileSync(join(fixture, 'config.json'), JSON.stringify(dockerConfig));

const settings = {
  REGISTRY_PASSWORD: 'fixture-registry',
  IDENTITY_PASSWORD: 'fixture-identity',
  ROOMSCANNER_IDENTITY_ACCESS_KEY: 'fixture-access',
  ROOMSCANNER_IDENTITY_SEALING_KEY: 'fixture-sealing',
  STRIPE_RELAY_ADDRESS: '10.43.0.1',
  TESTING_GOOGLE_BRIDGE_SUBNET: '10.42.0.0/29',
  TESTING_GOOGLE_IDENTITY_IP: '10.42.0.2',
  TESTING_GOOGLE_ADAPTER_IP: '10.42.0.1',
};
const google = 'infra/testing-cd/compose.google-oauth.yml';
const base = ['dev', 'demo-memory', 'testing-ingress'].map(name => 'infra/compose.' + name + '.yml');

function render(overlays, env = settings) {
  return spawnSync('docker', ['compose', '--project-directory', fixture,
    ...overlays.flatMap(file => ['-f', file]), 'config', '--format', 'json'],
    { cwd: root, encoding: 'utf8', env: { ...os, DOCKER_CONFIG: fixture, ...env } });
}

function config(overlays) {
  const result = render(overlays);
  assert.equal(result.status, 0, result.stderr);
  return JSON.parse(result.stdout);
}

test('without the installed overlay the existing Testing stack has no Google route', () => {
  const stack = config(base);
  assert.equal(stack.networks['google-oauth'], undefined);
  assert.equal(stack.services['identity-service'].extra_hosts, undefined);
  assert.equal(stack.services['identity-service'].environment['roomscanner.identity.sso.enabled'], 'false');
  assert.deepEqual(stack.services['commerce-service'].extra_hosts, ['api.stripe.com=10.43.0.1']);
});

test('the optional private bridge changes only Identity, without enabling SSO', () => {
  const ordinary = config(base);
  const installed = config([...base, google]);
  const identity = installed.services['identity-service'];
  assert.deepEqual(identity, {
    ...ordinary.services['identity-service'],
    networks: { ...ordinary.services['identity-service'].networks, 'google-oauth': { interface_name: 'eth4', ipv4_address: '10.42.0.2' } },
    extra_hosts: ['oauth2.googleapis.com=10.42.0.1'],
  });
  assert.deepEqual(installed.services, { ...ordinary.services, 'identity-service': identity });
  const bridge = installed.networks['google-oauth'];
  assert.equal(bridge.internal, true);
  assert.equal(bridge.external ?? false, false);
  assert.equal(bridge.enable_ipv6 ?? false, false);
  assert.deepEqual(bridge.ipam.config, [{ subnet: '10.42.0.0/29', gateway: '10.42.0.1' }]);
  assert.deepEqual(installed.networks, { ...ordinary.networks, 'google-oauth': bridge });
});

test('the installed overlay cannot silently use missing bridge or peer settings', () => {
  for (const key of ['TESTING_GOOGLE_BRIDGE_SUBNET', 'TESTING_GOOGLE_IDENTITY_IP', 'TESTING_GOOGLE_ADAPTER_IP']) {
    const missing = { ...settings };
    delete missing[key];
    const result = render([...base, google], missing);
    assert.notEqual(result.status, 0, key);
    assert.match(result.stderr, new RegExp(key));
  }
});
