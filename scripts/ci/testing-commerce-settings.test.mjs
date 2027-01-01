import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const installed = mkdtempSync(join(tmpdir(), 'testing-stack-'));
const empty = mkdtempSync(join(tmpdir(), 'testing-stack-'));
const settings = {
  REGISTRY_PASSWORD: 'registry',
  STRIPE_SECRET_KEY: 'stripe-test-key',
  STRIPE_PUBLISHABLE_KEY: 'stripe-publishable-key',
  COMMERCE_WEBHOOK_SECRET: 'webhook-secret',
  GATEWAY_COMMERCE_SECRET: 'gateway-secret',
  ROOMSCANNER_IDENTITY_ACCESS_KEY: 'access-key',
  GATEWAY_REDIS_PASSWORD: 'gateway-redis-password',
  TESTING_PUBLIC_ORIGIN: 'https://testing.example',
  TESTING_COMMERCE_PROFILES: 'local,commerce',
};
for (const unit of ['commerce', 'gateway']) {
  copyFileSync(join(root, `infra/testing-cd/${unit}.env.example`), join(installed, `.env.testing-${unit}`));
}
after(() => [installed, empty].forEach(folder => rmSync(folder, { recursive: true })));

function docker(args, env = {}) {
  return spawnSync('docker', args, { cwd: root, encoding: 'utf8', env: { ...process.env, ...env } });
}

/** Merges the files Testing uses, except its private compose.feature.yml. */
function render(directory, env) {
  const files = ['dev', 'demo-memory', 'testing-ingress'].flatMap(name => ['-f', `infra/compose.${name}.yml`]);
  return docker(['compose', '--project-directory', directory, ...files, 'config', '--format', 'json'], env);
}

function services(directory, env) {
  const result = render(directory, env);
  assert.equal(result.status, 0, result.stderr);
  return JSON.parse(result.stdout).services;
}

test('without the two files Commerce and the gateway keep their current profile', () => {
  const stack = services(empty, { REGISTRY_PASSWORD: 'registry', TESTING_COMMERCE_PROFILES: '' });

  assert.equal(stack['commerce-service'].environment.SPRING_PROFILES_ACTIVE, 'local');
  assert.equal(stack['commerce-service'].environment.STRIPE_SECRET_KEY, undefined);
  assert.equal(stack['api-gateway'].environment.SPRING_PROFILES_ACTIVE, undefined);
});

test('the installed files turn on payments and partner links but not payout setup', () => {
  const stack = services(installed, settings);
  const commerce = stack['commerce-service'].environment;
  const gateway = stack['api-gateway'];

  assert.equal(commerce.SPRING_PROFILES_ACTIVE, 'local,commerce');
  assert.equal(commerce.COMMERCE_PROVIDER_KAFKA_ENABLED, 'true');
  assert.equal(commerce.COMMERCE_PMS_RETURN_ORIGIN, 'https://testing.example');
  assert.equal(commerce.COMMERCE_PREMIUM_CHECKOUT_ORIGIN, '');
  assert.equal(commerce.COMMERCE_PAYOUT_ACCOUNTS_ENABLED, 'false');
  assert.equal(commerce.COMMERCE_PAYOUT_RETURN_URL, 'https://testing.example/partner-fixture/payouts/return');
  assert.equal(gateway.environment.SPRING_PROFILES_ACTIVE, 'commerce');
  assert.equal(gateway.environment.GATEWAY_COMMERCE_SECRET, commerce.GATEWAY_COMMERCE_SECRET);
  assert.deepEqual(Object.keys(gateway.networks).sort(), ['app', 'cache-identity', 'edge']);
  assert.equal(gateway.environment.STRIPE_SECRET_KEY, undefined);
});

test('a staged Testing Premium origin is independent of the PMS portal origin', () => {
  const commerce = services(installed, {
    ...settings, TESTING_PREMIUM_CHECKOUT_ORIGIN: 'https://premium-testing.example',
  })['commerce-service'].environment;
  assert.equal(commerce.COMMERCE_PREMIUM_CHECKOUT_ORIGIN, 'https://premium-testing.example');
  assert.equal(commerce.COMMERCE_PMS_RETURN_ORIGIN, 'https://testing.example');
  assert.equal(commerce.SPRING_PROFILES_ACTIVE, 'local,commerce');
});

test('every service on Testing has room above its measured peak', () => {
  const stack = services(empty, { REGISTRY_PASSWORD: 'registry', TESTING_COMMERCE_PROFILES: '' });
  const limit = name => Number(stack[name].mem_limit) / 1024 / 1024;
  const heap = name => Number(/-Xmx(\d+)m/.exec(stack[name].environment.JAVA_TOOL_OPTIONS)?.[1]);

  assert.deepEqual([limit('identity-service'), heap('identity-service')], [512, 256]);
  for (const name of ['discovery-service', 'commerce-service', 'event-service', 'notification-service',
    'review-service', 'api-gateway', 'service-registry']) {
    assert.deepEqual([limit(name), heap(name)], [384, 128], name);
  }
  assert.equal(limit('kafka'), 576);
  assert.equal(limit('postgres'), 320);
});

test('only Commerce is pointed at the Stripe relay', () => {
  const stripeHosts = values => Object.entries(services(installed, values))
    .filter(([, service]) => service.extra_hosts)
    .map(([name, service]) => [name, service.extra_hosts]);

  assert.deepEqual(stripeHosts({ ...settings, STRIPE_RELAY_ADDRESS: '172.22.0.1' }),
    [['commerce-service', ['api.stripe.com=172.22.0.1']]]);
  assert.deepEqual(stripeHosts(settings), [['commerce-service', ['api.stripe.com=127.0.0.1']]]);
});

test('a missing secret stops the installation', () => {
  for (const name of ['STRIPE_SECRET_KEY', 'GATEWAY_COMMERCE_SECRET', 'GATEWAY_REDIS_PASSWORD', 'TESTING_PUBLIC_ORIGIN']) {
    const result = render(installed, { ...settings, [name]: '' });
    assert.notEqual(result.status, 0, name);
    assert.match(result.stderr, new RegExp(name));
  }
});

test('the gateway can only check revoked sessions in Redis', () => {
  const { command, image, environment } = services(installed, settings)['redis-identity'];
  // Compose doubles a dollar sign that belongs to the container's own shell.
  const [shell, ...args] = command.map(part => part.replaceAll('$$', '$'));

  const start = password => docker(['run', '--detach', '--rm', '--env', `REDIS_PASSWORD=${environment.REDIS_PASSWORD}`,
    '--env', `GATEWAY_REDIS_PASSWORD=${password}`, '--entrypoint', shell, image, ...args]).stdout.trim();
  const ask = (container, user, password, ...query) => docker(['exec', '--env', `REDISCLI_AUTH=${password}`, container,
    'redis-cli', '--no-auth-warning', '--user', user, '--raw', ...query]).stdout.trim();
  const ready = container => {
    for (let tries = 0; tries < 50; tries += 1) {
      if (ask(container, 'default', environment.REDIS_PASSWORD, 'ping') === 'PONG') return;
      spawnSync('docker', ['exec', container, 'sleep', '0.2']);
    }
    assert.fail(docker(['logs', container]).stdout);
  };

  const container = start(environment.GATEWAY_REDIS_PASSWORD);
  try {
    ready(container);
    const gateway = (...query) => ask(container, 'gateway', environment.GATEWAY_REDIS_PASSWORD, ...query);
    assert.equal(gateway('exists', 'identity:revoked:1'), '0');
    assert.match(gateway('get', 'identity:revoked:1'), /NOPERM/);
    assert.match(gateway('exists', 'identity:other'), /NOPERM/);
  } finally {
    docker(['stop', '--time', '1', container]);
  }

  const withoutGateway = start('');
  try {
    ready(withoutGateway);
    assert.equal(ask(withoutGateway, 'default', environment.REDIS_PASSWORD, 'acl', 'users'), 'default');
  } finally {
    docker(['stop', '--time', '1', withoutGateway]);
  }
});
