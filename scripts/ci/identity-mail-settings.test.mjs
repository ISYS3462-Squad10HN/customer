import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const fixture = mkdtempSync(join(tmpdir(), 'roomscanner-mail-'));
after(() => rmSync(fixture, { recursive: true }));

// Render only. Do not inherit any real deployment settings or contact Docker's daemon.
const os = Object.fromEntries([
  'PATH', 'HOME', 'USERPROFILE', 'SystemRoot', 'WINDIR', 'SystemDrive', 'ComSpec', 'PATHEXT',
  'ProgramFiles', 'ProgramFiles(x86)', 'ProgramData', 'ALLUSERSPROFILE',
  'LOCALAPPDATA', 'APPDATA', 'TEMP', 'TMP', 'TMPDIR',
].map(name => [name, process.env[name]]).filter(([, value]) => value !== undefined));
const prefix = 'roomscanner.identity.mail.';
const sso = 'roomscanner.identity.sso.';
const vm = {
  ROOMSCANNER_VM_PRIVATE_IP: '192.0.2.11',
  ROOMSCANNER_EUREKA_URLS: 'http://192.0.2.14:8761/eureka/',
  ROOMSCANNER_KAFKA_ADVERTISED_HOST: 'kafka.example',
};
const testing = {
  REGISTRY_PASSWORD: 'fixture-registry',
  IDENTITY_PASSWORD: 'fixture-identity',
  ROOMSCANNER_IDENTITY_ACCESS_KEY: 'fixture-access',
  ROOMSCANNER_IDENTITY_SEALING_KEY: 'fixture-sealing',
};

function render(overlays, args, env) {
  const files = overlays.flatMap(name => ['-f', `infra/compose.${name}.yml`]);
  const result = spawnSync('docker', ['compose', ...args, ...files, 'config', '--format', 'json'],
    { cwd: root, encoding: 'utf8', env: { ...os, ...env } });
  assert.equal(result.status, 0, result.stderr);
  const services = JSON.parse(result.stdout).services;
  for (const [name, service] of Object.entries(services)) {
    if (name !== 'identity-service') {
      assert.equal(Object.keys(service.environment ?? {}).some(key =>
        key.startsWith(prefix) || key.startsWith('ROOMSCANNER_IDENTITY_MAIL_') || key.startsWith(sso)), false, name);
    }
  }
  return services['identity-service'].environment;
}

function production(values = {}, inherited = {}, sandbox = false) {
  const file = join(fixture, 'production.env');
  writeFileSync(file, Object.entries(values).map(([key, value]) => `${key}=${value}\n`).join(''));
  return render(['dev', 'deploy', 'vm', sandbox ? 'production-sandbox' : 'production-mail-auth'],
    ['--env-file', 'infra/.env.dev.example', '--env-file', file], { ...vm, ...inherited });
}

function testIdentity(values = {}, authenticated = false) {
  const file = join(fixture, '.env.testing-identity');
  let template = readFileSync(join(root, 'infra/testing-cd/identity.env.example'), 'utf8');
  if (authenticated) template = template.replace(/^# (roomscanner\.identity\.mail\.(username|password)=)/gm, '$1');
  writeFileSync(file, template);
  return render(['dev', 'demo-memory', 'testing-ingress'], ['--project-directory', fixture],
    { ...testing, ...values });
}

function expectedMail(env, enabled, origin, host, client, from, port) {
  assert.deepEqual(Object.fromEntries(['enabled', 'portal-origin', 'host', 'client-hostname', 'from', 'port']
    .map(key => [key, env[prefix + key]])),
    { enabled, 'portal-origin': origin, host, 'client-hostname': client, from, port });
}

test('ordinary VM registration does not enable account mail or accept Testing settings', () => {
  const env = production({ ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED: 'true' }, {
    TESTING_IDENTITY_MAIL_ENABLED: 'true',
    TESTING_IDENTITY_MAIL_HOST: 'testing-relay.example',
    TESTING_IDENTITY_MAIL_PORTAL_ORIGIN: 'https://testing.example',
  });
  expectedMail(env, 'false', '', '', '', '', '587');
  assert.equal(env['roomscanner.identity.sign-in.enabled'], 'true');
  assert.equal(env.ROOMSCANNER_IDENTITY_MAIL_USERNAME ?? undefined, undefined);
  assert.equal(env.ROOMSCANNER_IDENTITY_MAIL_PASSWORD ?? undefined, undefined);
});

test('the existing private VM environment can stage exact mail settings for Identity alone', () => {
  const env = production({
    ROOMSCANNER_IDENTITY_MAIL_ENABLED: 'false',
    ROOMSCANNER_IDENTITY_MAIL_PORTAL_ORIGIN: 'https://portal.example',
    ROOMSCANNER_IDENTITY_MAIL_HOST: 'relay.example',
    ROOMSCANNER_IDENTITY_MAIL_CLIENT_HOSTNAME: 'backend.example',
    ROOMSCANNER_IDENTITY_MAIL_FROM: 'sender@example.test',
    ROOMSCANNER_IDENTITY_MAIL_PORT: '2525',
    ROOMSCANNER_IDENTITY_MAIL_USERNAME: 'fixture-username',
    ROOMSCANNER_IDENTITY_MAIL_PASSWORD: 'fixture-not-a-password',
  });
  expectedMail(env, 'false', 'https://portal.example', 'relay.example', 'backend.example',
    'sender@example.test', '2525');
  assert.equal(env.ROOMSCANNER_IDENTITY_MAIL_USERNAME, 'fixture-username');
  assert.equal(env.ROOMSCANNER_IDENTITY_MAIL_PASSWORD, 'fixture-not-a-password');
});

test('Production sandbox uses only its synthetic unauthenticated mail settings', () => {
  const staged = {
    ROOMSCANNER_IDENTITY_MAIL_ENABLED: 'true',
    ROOMSCANNER_IDENTITY_MAIL_HOST: 'ordinary-mail.example.invalid',
    ROOMSCANNER_IDENTITY_MAIL_PORT: '587',
    ROOMSCANNER_IDENTITY_MAIL_CLIENT_HOSTNAME: 'ordinary-client.example.invalid',
    ROOMSCANNER_IDENTITY_MAIL_FROM: 'ordinary@example.invalid',
    ROOMSCANNER_IDENTITY_MAIL_PORTAL_ORIGIN: 'https://ordinary.example.invalid',
    ROOMSCANNER_IDENTITY_MAIL_USERNAME: 'ordinary-fixture-user',
    ROOMSCANNER_IDENTITY_MAIL_PASSWORD: 'ordinary-fixture-not-a-password',
    ROOMSCANNER_SANDBOX_MAIL_ENABLED: 'true',
  };
  const authKeys = [
    'ROOMSCANNER_IDENTITY_MAIL_USERNAME', 'ROOMSCANNER_IDENTITY_MAIL_PASSWORD',
    prefix + 'username', prefix + 'password',
  ];
  for (const ip of ['192.0.2.11', '192.0.2.12']) {
    const vm = { ROOMSCANNER_VM_PRIVATE_IP: ip };
    const ordinary = production(staged, vm);
    assert.equal(ordinary.ROOMSCANNER_IDENTITY_MAIL_USERNAME, staged.ROOMSCANNER_IDENTITY_MAIL_USERNAME);
    assert.equal(ordinary.ROOMSCANNER_IDENTITY_MAIL_PASSWORD, staged.ROOMSCANNER_IDENTITY_MAIL_PASSWORD);
    for (const inherited of [vm, {
      ...vm,
      ROOMSCANNER_IDENTITY_MAIL_USERNAME: 'ambient-fixture-user',
      ROOMSCANNER_IDENTITY_MAIL_PASSWORD: 'ambient-fixture-not-a-password',
    }]) {
      for (const enabled of ['false', 'true']) {
        const sandbox = production({ ...staged, ROOMSCANNER_SANDBOX_MAIL_ENABLED: enabled }, inherited, true);
        expectedMail(sandbox, enabled, 'https://roomscanner.itsb1n.id.vn', '172.31.251.1',
          'production.roomscanner.invalid', 'roomscanner@example.invalid', '1587');
        for (const key of authKeys) {
          assert.equal(Object.hasOwn(sandbox, key), false, `sandbox must omit ${key}`);
        }
      }
    }
  }
});

test('Testing mail is off by default, without inheriting VM mail settings', () => {
  const env = testIdentity({
    ROOMSCANNER_IDENTITY_MAIL_ENABLED: 'true',
    ROOMSCANNER_IDENTITY_MAIL_HOST: 'production-relay.example',
    ROOMSCANNER_IDENTITY_MAIL_PORTAL_ORIGIN: 'https://production.example',
  });
  expectedMail(env, 'false', '', '', '', '', '587');
  assert.equal(env[prefix + 'username'], undefined);
  assert.equal(env[prefix + 'password'], undefined);
});

test('Testing can stage its own mail origin, client and paired authentication without mail delivery', () => {
  const env = testIdentity({
    TESTING_IDENTITY_MAIL_ENABLED: 'false',
    TESTING_IDENTITY_MAIL_PORTAL_ORIGIN: 'https://testing.example',
    TESTING_IDENTITY_MAIL_HOST: 'testing-relay.example',
    TESTING_IDENTITY_MAIL_CLIENT_HOSTNAME: 'testing-client.example',
    TESTING_IDENTITY_MAIL_FROM: 'testing@example.test',
    TESTING_IDENTITY_MAIL_USERNAME: 'testing-fixture-username',
    TESTING_IDENTITY_MAIL_PASSWORD: 'testing-fixture-not-a-password',
  }, true);
  expectedMail(env, 'false', 'https://testing.example', 'testing-relay.example', 'testing-client.example',
    'testing@example.test', '587');
  assert.equal(env[prefix + 'username'], 'testing-fixture-username');
  assert.equal(env[prefix + 'password'], 'testing-fixture-not-a-password');
});

function expectedGoogle(env, enabled, id, secret, redirect) {
  assert.deepEqual(['enabled', 'google.client-id', 'google.client-secret', 'google.redirect-uri']
    .map(key => env[sso + key]), [enabled, id, secret, redirect]);
}
const google = environment => ({
  [`${environment}_IDENTITY_SSO_ENABLED`]: 'true',
  [`${environment}_IDENTITY_GOOGLE_CLIENT_ID`]: `${environment}-fixture-id`,
  [`${environment}_IDENTITY_GOOGLE_CLIENT_SECRET`]: `${environment}-fixture-not-a-secret`,
  [`${environment}_IDENTITY_GOOGLE_REDIRECT_URI`]: `https://${environment}.example/sign-in/complete`,
});
const googleValues = environment => ['true', `${environment}-fixture-id`, `${environment}-fixture-not-a-secret`,
  `https://${environment}.example/sign-in/complete`];

test('Google sign-in is off by default and neither environment takes the client of the other', () => {
  expectedGoogle(production({ ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED: 'true' }, google('TESTING')), 'false', '', '', '');
  expectedGoogle(testIdentity(google('ROOMSCANNER')), 'false', '', '', '');
});

test('each environment gives its own Google client to Identity alone, with sign-in on', () => {
  for (const [env, environment] of [
    [production({ ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED: 'true', ...google('ROOMSCANNER') }), 'ROOMSCANNER'],
    [testIdentity(google('TESTING')), 'TESTING'],
  ]) {
    // Identity does not start with Google on and sign-in off.
    assert.equal(env['roomscanner.identity.sign-in.enabled'], 'true');
    expectedGoogle(env, ...googleValues(environment));
  }
});
