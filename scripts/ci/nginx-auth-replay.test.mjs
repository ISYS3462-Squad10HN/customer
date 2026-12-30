import assert from 'node:assert/strict';
import { execFile, execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { get as httpGet } from 'node:http';
import { get as httpsGet } from 'node:https';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, test } from 'node:test';
import { setTimeout as wait } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';

const infra = new URL('../../infra/', import.meta.url);
const path = name => fileURLToPath(new URL(name, infra));
const read = name => readFileSync(new URL(name, infra), 'utf8');
const ingresses = { 'nginx/testing.conf': 8080, 'nginx/https.conf.template': 8443 };

test('every proxy that retries a request leaves /api/auth/ out', () => {
  for (const name of ['docker/web.conf', ...Object.keys(ingresses)]) {
    const text = read(name);
    assert.equal(text.match(/proxy_next_upstream error/g)?.length, 1, `${name} has one retrying location`);
    const [, upstream, auth] = text.match(
      /proxy_pass (\S+);\s[^{}]*proxy_next_upstream error[^{}]*location \/api\/auth\/ \{([^{}]*)\}/) ?? [];
    // One header set here would drop every header of the location around it.
    assert.deepEqual(auth?.split('\n').map(line => line.trim()).filter(Boolean),
      [`proxy_pass ${upstream};`, 'proxy_next_upstream off;'], name);
  }
});

test('Compose hands the proxies to the gateway and names none itself', () => {
  assert.match(read('compose.dev.yml'), /^ {6}GATEWAY_TRUSTED_PEERS: "\$\{GATEWAY_TRUSTED_PEERS:-\}"$/m);
});

const docker = async (...args) => {
  const { stdout, stderr } = await promisify(execFile)('docker', args);
  return `${stdout}${stderr}`.trim();
};

/** Two gateways behind two web containers behind one ingress, all with the nginx image of the web app. */
async function stack(ingress, trustsTunnel, check) {
  const image = read('docker/web.Dockerfile').match(/^FROM (\S+)/m)[1];
  const network = `auth-replay-${randomBytes(6).toString('hex')}`;
  const dir = mkdtempSync(join(tmpdir(), 'auth-replay-'));
  const names = [];
  const run = async (alias, ...options) => {
    const name = `${network}-${names.length}`;
    names.push(name);
    await docker('run', '--detach', '--name', name, '--network', network, '--network-alias', alias, ...options, image);
    return name;
  };
  try {
    // Reads the request, as Identity would, and then hangs up without an answer.
    writeFileSync(join(dir, 'gateway.conf'), `log_format seen 'seen $request_method $uri from [$http_x_forwarded_for]';
server {
  listen 8080;
  access_log /dev/stdout seen;
  location = /api/ready { return 204; }
  location / { return 444; }
}
`);
    chmodSync(dir, 0o755);
    const secure = ingresses[ingress] === 8443;
    if (secure) {
      execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1', '-subj', '/CN=localhost',
        '-keyout', join(dir, 'privkey.pem'), '-out', join(dir, 'fullchain.pem')], { stdio: 'ignore' });
      // A synthetic key. The nginx user of the container has to read it.
      chmodSync(join(dir, 'privkey.pem'), 0o644);
    }
    await docker('network', 'create', network);
    const subnet = await docker('network', 'inspect', '--format', '{{(index .IPAM.Config 0).Subnet}}', network);
    const conf = `${join(dir, 'gateway.conf')}:/etc/nginx/conf.d/default.conf:ro`;
    const gateways = await Promise.all([1, 2].map(() => run('api-gateway', '--volume', conf)));
    await Promise.all([1, 2].map(() => run('web', '--env', 'ROOMSCANNER_GATEWAY_ENDPOINT=api-gateway:8080',
      '--env', 'NGINX_ENVSUBST_FILTER=^ROOMSCANNER_GATEWAY_ENDPOINT$',
      '--volume', `${path('docker/web.conf')}:/etc/nginx/templates/default.conf.template:ro`)));
    const front = await run('nginx', '--publish', `127.0.0.1::${ingresses[ingress]}`, ...(secure
      ? ['--env', 'NGINX_ENVSUBST_FILTER=^ROOMSCANNER_(SERVER_NAME|TUNNEL_NETWORK)$',
        '--env', 'ROOMSCANNER_SERVER_NAME=localhost',
        '--env', `ROOMSCANNER_TUNNEL_NETWORK=${trustsTunnel ? subnet : '127.0.0.1'}`,
        '--volume', `${dir}:/etc/nginx/tls:ro`,
        '--volume', `${path(ingress)}:/etc/nginx/templates/default.conf.template:ro`]
      : ['--volume', `${path(ingress)}:/etc/nginx/conf.d/default.conf:ro`]));
    const port = (await docker('port', front, String(ingresses[ingress]))).match(/:(\d+)$/m)[1];

    const send = (uri, headers = {}) => new Promise((resolve, reject) => {
      // The certificate was made a moment ago for this container.
      const options = { host: '127.0.0.1', port, path: uri, headers, timeout: 15_000, rejectUnauthorized: false };
      const request = (secure ? httpsGet : httpGet)(options, response => {
        response.resume();
        response.on('end', () => resolve(response.statusCode));
      });
      request.on('timeout', () => request.destroy(new Error(`no answer for ${uri}`)));
      request.on('error', reject);
    });
    const seen = async uri => (await Promise.all(gateways.map(name => docker('logs', name)))).join('\n').split('\n')
      .filter(line => line.startsWith('seen ') && line.split(' ')[2] === uri);

    for (let tries = 1; (await send('/api/ready').catch(() => 0)) !== 204; tries += 1) {
      if (tries === 60) {
        assert.fail(`not ready:\n${(await Promise.all(names.map(name => docker('logs', name)))).join('\n')}`);
      }
      await wait(500);
    }
    await check(send, seen);
  } finally {
    if (names.length) await docker('rm', '--force', ...names).catch(() => {});
    await docker('network', 'rm', network).catch(() => {});
    rmSync(dir, { recursive: true, force: true });
  }
}

// Set CI=1 to run these on a computer with Docker and OpenSSL.
describe('a lost answer', { concurrency: true, skip: !process.env.CI && 'needs Docker' }, () => {
  for (const [ingress, trustsTunnel] of [
    ['nginx/testing.conf', true], ['nginx/https.conf.template', false], ['nginx/https.conf.template', true],
  ]) {
    const name = `${ingress}${trustsTunnel ? ' behind the tunnel' : ''}`;
    test(`${name}: a Google callback reaches one gateway once`, { timeout: 120_000 }, () =>
      stack(ingress, trustsTunnel, async (send, seen) => {
        const callback = '/api/auth/sso/google/callback';
        const visitor = { 'CF-Connecting-IP': '203.0.113.7', 'X-Forwarded-For': '198.51.100.9' };
        assert.equal(await send(`${callback}?code=synthetic&state=synthetic`, visitor), 502);
        // An ordinary read is tried again, so this stack would have shown a second callback.
        assert.equal(await send('/api/hotels'), 502);
        await wait(1_000);

        const callbacks = await seen(callback);
        assert.equal(callbacks.length, 1, callbacks.join('\n'));
        assert.ok((await seen('/api/hotels')).length > 1, 'the stack never retries, so it proves nothing');

        // The gateway counts by this address. What the visitor claims to be never gets that far.
        const chain = callbacks[0].match(/\[(.*)\]$/)[1].split(', ');
        assert.equal(chain.length, 2, callbacks[0]);
        assert.ok(!chain.includes('198.51.100.9'), callbacks[0]);
        // Only the Cloudflare tunnel is believed. Anyone else could send this header.
        assert.equal(chain[0] === '203.0.113.7', trustsTunnel, callbacks[0]);
      }));
  }
});
