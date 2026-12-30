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

/** The environment that deploy.sh gives a service on a backend VM. */
function environment(service, settings = {}) {
  const files = ['dev', 'deploy', 'vm'].flatMap(name => ['-f', `infra/compose.${name}.yml`]);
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

test('a deployment keeps Reviews from changing its schema or reading ratings', () => {
  assertIncludes(environment('review-service'), {
    REVIEWS_RATINGS_KAFKA_ENABLED: 'false',
    SPRING_FLYWAY_ENABLED: 'false',
    SPRING_SQL_INIT_MODE: 'never',
  });
});
