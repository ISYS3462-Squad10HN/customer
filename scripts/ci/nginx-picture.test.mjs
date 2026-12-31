import assert from 'node:assert/strict';
import { execFile, execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { chmodSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { request as httpRequest } from 'node:http';
import { request as httpsRequest } from 'node:https';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, test } from 'node:test';
import { setTimeout as wait } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';

const infra = new URL('../../infra/', import.meta.url);
const read = name => readFileSync(new URL(name, infra), 'utf8');
/** Each proxy, its port, and the name that it sends requests to. */
const proxies = {
  'docker/web.conf': [8080, 'api-gateway'],
  'nginx/testing.conf': [8080, 'web'],
  'nginx/https.conf.template': [8443, 'web'],
};

test('every proxy sends an upload once and keeps picture links out of its logs', () => {
  for (const name of Object.keys(proxies)) {
    const block = location => read(name).split(`location ${location} {`)[1]?.split('}')[0] ?? '';
    assert.match(block('= /api/customers/me/avatar'), /proxy_next_upstream off;/, name);
    assert.match(block('/api/customers/avatars/'), /access_log \S+ picture;\s+error_log \/dev\/null;/, name);
    assert.doesNotMatch(read(name).match(/log_format picture '(.*)';/)[1],
      /\$(request|request_uri|uri|args|http_referer)\b/, name);
  }
});

const docker = async (...args) => {
  const { stdout, stderr } = await promisify(execFile)('docker', args);
  return `${stdout}${stderr}`.trim();
};

/** One proxy in front of two servers that read a request and hang up without an answer. */
async function behind(name, check) {
  const image = read('docker/web.Dockerfile').match(/^FROM (\S+)/m)[1];
  const [port, upstream] = proxies[name];
  const secure = port === 8443;
  const network = `picture-${randomBytes(6).toString('hex')}`;
  const dir = mkdtempSync(join(tmpdir(), 'picture-'));
  const names = [];
  const run = async (...options) => {
    const id = `${network}-${names.length}`;
    names.push(id);
    await docker('run', '--detach', '--name', id, '--network', network, ...options, image);
    return id;
  };
  try {
    writeFileSync(join(dir, 'upstream.conf'), `log_format seen 'seen $request_method $uri';
server {
  listen 8080;
  client_max_body_size 5m;
  access_log /dev/stdout seen;
  location = /api/ready { return 204; }
  location /api/customers/avatars/whole { return 200 picture; }
  location / { return 444; }
}
`);
    chmodSync(dir, 0o755);
    if (secure) {
      execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1', '-subj', '/CN=localhost',
        '-keyout', join(dir, 'privkey.pem'), '-out', join(dir, 'fullchain.pem')], { stdio: 'ignore' });
      // A synthetic key. The nginx user of the container has to read it.
      chmodSync(join(dir, 'privkey.pem'), 0o644);
    }
    await docker('network', 'create', network);
    const upstreams = await Promise.all([1, 2].map(() => run('--network-alias', upstream,
      '--volume', `${join(dir, 'upstream.conf')}:/etc/nginx/conf.d/default.conf:ro`)));
    const conf = fileURLToPath(new URL(name, infra));
    const proxy = await run('--publish', `127.0.0.1::${port}`, '--volume', `${dir}:/etc/nginx/tls:ro`,
      '--env', 'NGINX_ENVSUBST_FILTER=^ROOMSCANNER_', '--env', 'ROOMSCANNER_GATEWAY_ENDPOINT=api-gateway:8080',
      '--env', 'ROOMSCANNER_SERVER_NAME=localhost', '--env', 'ROOMSCANNER_TUNNEL_ADDRESS=127.0.0.1',
      '--volume', name === 'nginx/testing.conf'
        ? `${conf}:/etc/nginx/conf.d/default.conf:ro` : `${conf}:/etc/nginx/templates/default.conf.template:ro`);
    const published = (await docker('port', proxy, String(port))).match(/:(\d+)$/m)[1];

    const send = (method, path, body) => new Promise((resolve, reject) => {
      // The certificate was made a moment ago for this container.
      const request = (secure ? httpsRequest : httpRequest)(
        { host: '127.0.0.1', port: published, method, path, timeout: 15_000, rejectUnauthorized: false },
        response => response.resume().on('end', () => resolve(response.statusCode)));
      request.on('timeout', () => request.destroy(new Error(`no answer for ${path}`)));
      request.on('error', reject);
      request.end(body);
    });
    const seen = async line => (await Promise.all(upstreams.map(id => docker('logs', id)))).join('\n').split('\n')
      .filter(entry => entry === `seen ${line}`).length;

    for (let tries = 1; (await send('GET', '/api/ready').catch(() => 0)) !== 204; tries += 1) {
      if (tries === 60) {
        assert.fail(`not ready:\n${(await Promise.all(names.map(id => docker('logs', id)))).join('\n')}`);
      }
      await wait(500);
    }
    await check({ send, seen, log: () => docker('logs', proxy) });
  } finally {
    if (names.length) await docker('rm', '--force', ...names).catch(() => {});
    await docker('network', 'rm', network).catch(() => {});
    rmSync(dir, { recursive: true, force: true });
  }
}

// Set CI=1 to run these on a computer with Docker and OpenSSL.
describe('a profile picture', { concurrency: true, skip: !process.env.CI && 'needs Docker' }, () => {
  for (const name of Object.keys(proxies)) {
    test(`${name}: an upload goes out once, and no log has a link`, { timeout: 120_000 }, () =>
      behind(name, async ({ send, seen, log }) => {
        // Nginx leaves a server that failed alone for 5 seconds. Both have to be back before the next request.
        const bothBack = () => wait(6_000);
        assert.equal(await send('GET', '/api/hotels'), 502);
        await bothBack();
        assert.equal(await send('PUT', '/api/customers/me/avatar', Buffer.alloc(2 * 1024 * 1024)), 502);
        await bothBack();
        assert.equal(await send('GET', '/api/customers/avatars/whole-synthetic-link'), 200);
        assert.equal(await send('GET', '/api/customers/avatars/lost-synthetic-link'), 502);
        await bothBack();
        assert.equal(await send('GET', '/api/customers/%61vatars/lost-synthetic-link'), 502);
        await wait(1_000);

        assert.equal(await seen('GET /api/hotels'), 2, 'this proxy never retries, so it proves nothing');
        assert.equal(await seen('PUT /api/customers/me/avatar'), 1);

        const written = await log();
        assert.match(written, /\[error\] .*\/api\/hotels/, 'this proxy logs no errors, so it proves nothing');
        assert.equal(written.match(/"GET \/api\/customers\/avatars\/\[hidden\]" (200|502) /g)?.length, 3, written);
        assert.doesNotMatch(written, /synthetic-link/);
      }));
  }
});
