import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../../', import.meta.url));
const placeholders = {
  ROOMSCANNER_TLS_DIR: './.ci-tls',
  ROOMSCANNER_VM_PRIVATE_IP: '192.0.2.13',
  ROOMSCANNER_EUREKA_URLS: 'http://192.0.2.14:8761/eureka/',
  ROOMSCANNER_KAFKA_ADVERTISED_HOST: 'kafka.example',
};

/** Merges the overlays that the web VM uses. */
function merge(...extra) {
  const files = ['dev', 'deploy', 'vm', 'ingress', ...extra].flatMap(name => ['-f', `infra/compose.${name}.yml`]);
  const result = spawnSync('docker', ['compose', '--env-file', 'infra/.env.dev.example', ...files, 'config', '--format', 'json'], {
    cwd: root, encoding: 'utf8', env: { ...process.env, ...placeholders },
  });
  assert.equal(result.status, 0, result.stderr);
  return JSON.parse(result.stdout);
}

test('the tunnel overlay only joins nginx to the private tunnel network', () => {
  const { networks: { tunnel, ...networks }, services, ...rest } = merge('tunnel');
  const { tunnel: joined, ...others } = services.nginx.networks;

  assert.deepEqual({ name: tunnel.name, external: tunnel.external }, { name: 'roomscanner-ingress', external: true });
  assert.equal(joined, null);
  assert.deepEqual({ ...rest, networks, services: { ...services, nginx: { ...services.nginx, networks: others } } }, merge());
});

test('nginx is published on localhost only and web not at all', () => {
  const { services } = merge('tunnel');

  assert.deepEqual(services.nginx.ports.map(port => port.host_ip), ['127.0.0.1']);
  assert.equal(services.web.ports, undefined);
});
