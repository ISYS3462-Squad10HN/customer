import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmdirSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const directory = mkdtempSync(join(tmpdir(), 'commerce-demo-render-'));
const envFile = join(directory, 'empty.env');
writeFileSync(envFile, '');
after(() => {
  unlinkSync(envFile);
  rmdirSync(directory);
});

// Keep the executable search path, not the user's Compose settings or credentials.
const processPaths = Object.fromEntries(Object.entries(process.env).filter(([name]) =>
  /^(path|systemroot|windir|comspec|pathext|temp|tmp|tmpdir|home|userprofile|appdata|localappdata|programfiles|programfiles\(x86\)|programdata)$/i.test(name)));
const placeholders = {
  REGISTRY_PASSWORD: 'render-registry',
  DATA_ADMIN_PASSWORD: 'render-admin',
  IDENTITY_PASSWORD: 'render-identity',
  GATEWAY_COMMERCE_SECRET: 'render-commerce',
  GATEWAY_REDIS_PASSWORD: 'render-gateway',
  COMMERCE_WEBHOOK_SECRET: 'render-webhook',
  ROOMSCANNER_IDENTITY_ACCESS_KEY: 'render-access',
  ROOMSCANNER_IDENTITY_SEALING_KEY: 'render-sealing',
};
const replyGroup = 'render-only-provider-group';
const returnOrigin = 'https://demo.example';
const modes = [
  { name: 'neither partner', pp: false, pms: false },
  { name: 'Provider Portal only', pp: true, pms: false },
  { name: 'PMS only', pp: false, pms: true },
  { name: 'both partners', pp: true, pms: true },
];

/** Only interpolate/merge the Compose model; never build or run a service. */
function render(pp, pms) {
  const settings = {
    ...processPaths,
    ...placeholders,
    DOCKER_CONFIG: directory,
    ...(pp && {
      COMMERCE_PROVIDER_KAFKA_ENABLED: 'true',
      COMMERCE_PROVIDER_KAFKA_QUOTE_REPLY_GROUP: replyGroup,
    }),
    ...(pms && {
      COMMERCE_PMS_KAFKA_ENABLED: 'true',
      COMMERCE_PMS_RETURN_ORIGIN: returnOrigin,
    }),
  };
  const files = ['dev', 'commerce-demo'].flatMap(name => ['-f', `infra/compose.${name}.yml`]);
  const result = spawnSync('docker', ['compose', '--env-file', envFile, ...files, 'config', '--format', 'json'], {
    cwd: root, encoding: 'utf8', env: settings,
  });
  assert.equal(result.status, 0, result.error?.message ?? result.stderr);
  return JSON.parse(result.stdout);
}

function withoutPartnerSettings(stack) {
  const copy = structuredClone(stack);
  const env = copy.services['commerce-service'].environment;
  for (const key of [
    'COMMERCE_PROVIDER_KAFKA_ENABLED', 'COMMERCE_PROVIDER_KAFKA_QUOTE_REPLY_GROUP',
    'COMMERCE_PMS_KAFKA_ENABLED', 'COMMERCE_PMS_RETURN_ORIGIN',
  ]) delete env[key];
  return copy;
}

let baseline;
const defaultStack = () => (baseline ??= render(false, false));
for (const { name, pp, pms } of modes) {
  test(`local Commerce demo: ${name}`, () => {
    const stack = !pp && !pms ? defaultStack() : render(pp, pms);
    const { services } = stack;
    const commerce = services['commerce-service'];
    const gateway = services['api-gateway'];
    const identity = services['identity-service'];
    const env = commerce.environment;

    assert.equal(env.COMMERCE_PROVIDER_KAFKA_ENABLED, String(pp));
    assert.equal(env.COMMERCE_PROVIDER_KAFKA_QUOTE_REPLY_GROUP, pp ? replyGroup : '');
    assert.equal(env.COMMERCE_PMS_KAFKA_ENABLED, String(pms));
    assert.equal(env.COMMERCE_PMS_RETURN_ORIGIN, pms ? returnOrigin : '');
    assert.equal(env.COMMERCE_PMS_PAYPAL_HOST, 'www.sandbox.paypal.com');
    assert.equal(env.COMMERCE_PAYOUT_ACCOUNTS_ENABLED, 'false');
    assert.equal(env.COMMERCE_PAYOUT_RETURN_URL, '');
    assert.equal(env.COMMERCE_PAYOUT_REFRESH_URL, '');

    assert.equal(env.SPRING_PROFILES_ACTIVE, 'local,commerce-demo');
    assert.equal(gateway.environment.SPRING_PROFILES_ACTIVE, 'commerce-demo');
    assert.equal(services.web.build.args.VITE_COMMERCE_DEMO, 'true');
    assert.equal(identity.environment['roomscanner.identity.registration.enabled'], 'true');
    assert.equal(identity.environment['roomscanner.identity.sign-in.enabled'], 'true');
    assert.equal(gateway.environment.ROOMSCANNER_IDENTITY_ACCESS_KEY, placeholders.ROOMSCANNER_IDENTITY_ACCESS_KEY);
    assert.equal(identity.environment['roomscanner.identity.session.access-key'], placeholders.ROOMSCANNER_IDENTITY_ACCESS_KEY);
    assert.equal(gateway.environment.GATEWAY_COMMERCE_SECRET, placeholders.GATEWAY_COMMERCE_SECRET);
    assert.equal(env.GATEWAY_COMMERCE_SECRET, placeholders.GATEWAY_COMMERCE_SECRET);
    assert.equal(gateway.environment.GATEWAY_REDIS_PASSWORD, placeholders.GATEWAY_REDIS_PASSWORD);
    assert.equal(services['redis-identity'].environment.GATEWAY_REDIS_PASSWORD, placeholders.GATEWAY_REDIS_PASSWORD);
    assert.deepEqual(Object.keys(gateway.networks).sort(), ['app', 'cache-identity', 'edge']);
    assert.deepEqual(Object.keys(commerce.networks).sort(), ['app', 'cache-commerce', 'data']);
    assert.deepEqual(gateway.ports.map(port => port.host_ip), ['127.0.0.1']);
    assert.deepEqual(services.web.ports.map(port => port.host_ip), ['127.0.0.1']);
    assert.equal(commerce.ports, undefined);

    // Selecting a partner cannot alter any other part of the local Compose model.
    if (pp || pms) assert.deepEqual(withoutPartnerSettings(stack), withoutPartnerSettings(defaultStack()));
  });
}
