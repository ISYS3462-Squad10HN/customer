import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const placeholders = {
  ROOMSCANNER_VM_PRIVATE_IP: '192.0.2.11',
  ROOMSCANNER_EUREKA_URLS: 'http://192.0.2.14:8761/eureka/',
  ROOMSCANNER_KAFKA_ADVERTISED_HOST: 'kafka.example',
};

/** The environment that deploy.sh gives a service on a VM. */
function environment(service, settings = {}, overlays = []) {
  const files = ['dev', 'deploy', 'vm', ...overlays].flatMap(name => ['-f', `infra/compose.${name}.yml`]);
  const result = spawnSync('docker', ['compose', '--env-file', 'infra/.env.dev.example', ...files, 'config', '--format', 'json'], {
    cwd: root, encoding: 'utf8', env: { ...process.env, ...placeholders, ...settings },
  });
  assert.equal(result.status, 0, result.stderr);
  return JSON.parse(result.stdout).services[service].environment;
}

function assertIncludes(actual, expected) {
  assert.deepEqual(Object.fromEntries(Object.keys(expected).map(key => [key, actual[key]])), expected);
}

for (const url of [
  'jdbc:postgresql://postgres.example:5432/commerce',
  'jdbc:postgresql://postgres.example:5432/commerce?sslmode=require',
]) {
  test(`a deployment keeps Commerce passive and its database read-only with ${url}`, () => {
    assertIncludes(environment('commerce-service', { ROOMSCANNER_COMMERCE_JDBC_URL: url }), {
      COMMERCE_DEMO_ENABLED: 'false',
      COMMERCE_PREMIUM_CHECKOUT_ORIGIN: '',
      COMMERCE_RELAY_ENABLED: 'false',
      SPRING_DATASOURCE_HIKARI_CONNECTIONINITSQL: 'SET default_transaction_read_only = on',
      SPRING_DATASOURCE_URL: url,
      SPRING_FLYWAY_ENABLED: 'false',
      SPRING_KAFKA_ADMIN_AUTO_CREATE: 'false',
      SPRING_KAFKA_LISTENER_AUTO_STARTUP: 'false',
      SPRING_SQL_INIT_MODE: 'never',
    });
  });
}

test('a staged Premium origin does not activate normal Production Commerce', () => {
  assertIncludes(environment('commerce-service', {
    COMMERCE_PREMIUM_CHECKOUT_ORIGIN: 'https://portal.example',
  }), {
    COMMERCE_PREMIUM_CHECKOUT_ORIGIN: 'https://portal.example',
    COMMERCE_DEMO_ENABLED: 'false',
    COMMERCE_RELAY_ENABLED: 'false',
    SPRING_DATASOURCE_HIKARI_CONNECTIONINITSQL: 'SET default_transaction_read_only = on',
  });
});

test('a deployment keeps Reviews from changing its schema or reading ratings', () => {
  assertIncludes(environment('review-service'), {
    REVIEWS_RATINGS_KAFKA_ENABLED: 'false',
    SPRING_FLYWAY_ENABLED: 'false',
    SPRING_SQL_INIT_MODE: 'never',
  });
});

const switches = ['registration', 'sign-in', 'profile'].map(name => `roomscanner.identity.${name}.enabled`);

test('a deployment keeps sign-in and the profile off until they are switched on', () => {
  assertIncludes(environment('identity-service'), Object.fromEntries(switches.map(name => [name, 'false'])));
});

test('sign-in gets both keys and all three account databases, and leaves the profile off', () => {
  const actual = environment('identity-service', {
    IDENTITY_PASSWORD: 'identity-password',
    ROOMSCANNER_IDENTITY_SIGN_IN_ENABLED: 'true',
    ROOMSCANNER_IDENTITY_SEALING_KEY: 'sealing-key',
    ROOMSCANNER_IDENTITY_ACCESS_KEY: 'access-key',
    ROOMSCANNER_IDENTITY_DIRECTORY_JDBC_URL: 'jdbc:directory',
    ROOMSCANNER_IDENTITY_SHARD_A_JDBC_URL: 'jdbc:a',
    ROOMSCANNER_IDENTITY_SHARD_B_JDBC_URL: 'jdbc:b',
  });
  assertIncludes(actual, Object.fromEntries(switches.map(name => [name, String(!name.includes('profile'))])));
  assertIncludes(actual, {
    'roomscanner.identity.sealing-key': 'sealing-key',
    'roomscanner.identity.session.access-key': 'access-key',
    'roomscanner.identity.directory.url': 'jdbc:directory',
    'roomscanner.identity.shards.a.url': 'jdbc:a',
    'roomscanner.identity.shards.b.url': 'jdbc:b',
  });
  for (const database of ['directory', 'shards.a', 'shards.b']) {
    assertIncludes(actual, {
      [`roomscanner.identity.${database}.username`]: 'identity',
      [`roomscanner.identity.${database}.password`]: 'identity-password',
    });
  }
});

test('Identity keeps memory free outside its heap for many sign-ins at once', () => {
  assertIncludes(environment('identity-service'), { JAVA_TOOL_OPTIONS: '-Xmx256m' });
});

test('the profile has its own switch', () => {
  assertIncludes(environment('identity-service', { ROOMSCANNER_IDENTITY_PROFILE_ENABLED: 'true' }), {
    'roomscanner.identity.profile.enabled': 'true',
    'roomscanner.identity.sign-in.enabled': 'false',
  });
});

test('the request limits of the gateway can be changed without a new image', () => {
  const limits = { GATEWAY_CUSTOMER_REQUESTS_PER_MINUTE: '120', GATEWAY_ANONYMOUS_REQUESTS_PER_MINUTE: '60' };
  assertIncludes(environment('api-gateway'), limits);
  const changed = { GATEWAY_CUSTOMER_REQUESTS_PER_MINUTE: '300', GATEWAY_ANONYMOUS_REQUESTS_PER_MINUTE: '90' };
  assertIncludes(environment('api-gateway', changed), changed);
});

test('the gateway and the ingress learn which proxies to believe', () => {
  const peers = '192.0.2.13,198.51.100.0/24';
  assertIncludes(environment('api-gateway', { GATEWAY_TRUSTED_PEERS: peers }), { GATEWAY_TRUSTED_PEERS: peers });

  const nginx = settings => environment('nginx', { ROOMSCANNER_TLS_DIR: '/tls', ...settings }, ['ingress']);
  // The container itself: nobody else is believed until the tunnel network is named.
  assertIncludes(nginx({}), { ROOMSCANNER_TUNNEL_ADDRESS: '127.0.0.1' });
  assertIncludes(nginx({ ROOMSCANNER_TUNNEL_ADDRESS: '198.51.100.7' }), {
    NGINX_ENVSUBST_FILTER: '^ROOMSCANNER_(SERVER_NAME|TUNNEL_ADDRESS)$$', // Compose prints $ as $$.
    ROOMSCANNER_TUNNEL_ADDRESS: '198.51.100.7',
  });
});
