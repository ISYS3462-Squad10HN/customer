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
const path = name => fileURLToPath(new URL(name, infra));
const read = name => readFileSync(new URL(name, infra), 'utf8');
const ingresses = { 'nginx/testing.conf': 8080, 'nginx/https.conf.template': 8443 };

test('the review collection and item inherit proxy headers but never retry', () => {
  for (const name of ['docker/web.conf', ...Object.keys(ingresses)]) {
    const text = read(name);
    const [, upstream] = text.match(/proxy_pass (\S+);\s[^{}]*proxy_next_upstream error/) ?? [];
    assert.ok(upstream, name);
    for (const [, location] of [
      text.match(/location = \/api\/reviews \{([^{}]*)\}/) ?? [],
      text.match(/location \/api\/reviews\/ \{([^{}]*)\}/) ?? [],
    ]) {
      assert.deepEqual(location?.split('\n').map(line => line.trim()).filter(Boolean),
        [`proxy_pass ${upstream};`, 'proxy_next_upstream off;'], name);
    }
  }
});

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

/**
 * Two gateways behind two web containers behind one ingress, all with the nginx image of the web app.
 * The production template also gets the networks of the web VM: nginx publishes HTTPS on the edge network and shares
 * an internal network with the tunnel.
 */
async function stack(ingress, check) {
  const image = read('docker/web.Dockerfile').match(/^FROM (\S+)/m)[1];
  const network = `auth-replay-${randomBytes(6).toString('hex')}`;
  const dir = mkdtempSync(join(tmpdir(), 'auth-replay-'));
  const names = [];
  const run = async (alias, ...options) => {
    const name = `${network}-${names.length}`;
    names.push(name);
    const on = options.includes('--network') ? [] : ['--network', network];
    await docker('run', '--detach', '--name', name, ...on, '--network-alias', alias, ...options, image);
    return name;
  };
  const address = (name, on = network) => docker('inspect', '--format',
    `{{(index .NetworkSettings.Networks "${on}").IPAddress}}`, name);
  try {
    // Reads the request, as Identity would, and then hangs up without an answer. Only the two paths below are answered.
    writeFileSync(join(dir, 'gateway.conf'), `log_format seen 'seen $request_method $uri from [$http_x_forwarded_for, $remote_addr]';
server {
  listen 8080;
  access_log /dev/stdout seen;
  location = /api/ready { return 204; }
  location /api/counted/ { return 204; }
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
    const tunnelNetwork = `${network}-tunnel`;
    if (secure) await docker('network', 'create', '--internal', tunnelNetwork);
    const [tunnel, besideTunnel, besideWeb] = secure ? await Promise.all([
      run('tunnel', '--network', tunnelNetwork), run('other', '--network', tunnelNetwork), run('other')]) : [];
    const conf = `${join(dir, 'gateway.conf')}:/etc/nginx/conf.d/default.conf:ro`;
    const gateways = await Promise.all([1, 2].map(() => run('api-gateway', '--volume', conf)));
    const webs = await Promise.all([1, 2].map(() => run('web', '--env', 'ROOMSCANNER_GATEWAY_ENDPOINT=api-gateway:8080',
      '--env', 'NGINX_ENVSUBST_FILTER=^ROOMSCANNER_GATEWAY_ENDPOINT$',
      '--volume', `${path('docker/web.conf')}:/etc/nginx/templates/default.conf.template:ro`)));
    const front = await run('nginx', '--publish', `127.0.0.1::${ingresses[ingress]}`, ...(secure
      ? ['--env', 'NGINX_ENVSUBST_FILTER=^ROOMSCANNER_(SERVER_NAME|TUNNEL_ADDRESS)$',
        '--env', 'ROOMSCANNER_SERVER_NAME=localhost',
        '--env', `ROOMSCANNER_TUNNEL_ADDRESS=${await address(tunnel, tunnelNetwork)}`,
        '--volume', `${dir}:/etc/nginx/tls:ro`,
        '--volume', `${path(ingress)}:/etc/nginx/templates/default.conf.template:ro`]
      : ['--volume', `${path(ingress)}:/etc/nginx/conf.d/default.conf:ro`]));
    if (secure) await docker('network', 'connect', '--alias', 'nginx', tunnelNetwork, front);
    const port = (await docker('port', front, String(ingresses[ingress]))).match(/:(\d+)$/m)[1];

    const send = (uri, headers = {}, method = 'GET') => new Promise((resolve, reject) => {
      // The certificate was made a moment ago for this container.
      const options = { host: '127.0.0.1', port, path: uri, headers, method, timeout: 15_000, rejectUnauthorized: false };
      const request = (secure ? httpsRequest : httpRequest)(options, response => {
        response.resume();
        response.on('end', () => resolve(response.statusCode));
      });
      request.on('timeout', () => request.destroy(new Error(`no answer for ${uri}`)));
      request.on('error', reject);
      request.end();
    });
    const seen = async uri => (await Promise.all(gateways.map(name => docker('logs', name)))).join('\n').split('\n')
      .filter(line => line.startsWith('seen ') && line.split(' ')[2] === uri);

    for (let tries = 1; (await send('/api/ready').catch(() => 0)) !== 204; tries += 1) {
      if (tries === 60) {
        assert.fail(`not ready:\n${(await Promise.all(names.map(name => docker('logs', name)))).join('\n')}`);
      }
      await wait(500);
    }
    /** The same request from inside a container. */
    const sendFrom = (container, url, headers) => docker('exec', container, 'curl', '--silent', '--insecure',
      '--max-time', '15', '--output', '/dev/null', '--write-out', '%{http_code}',
      ...Object.entries(headers).flatMap(([name, value]) => ['--header', `${name}: ${value}`]), url);
    // The gateway goes left past the proxies it trusts, at most twice, and counts by the next address.
    const proxies = await Promise.all([front, ...webs].map(name => address(name)));
    const countedAs = async uri => {
      const lines = await seen(uri);
      assert.equal(lines.length, 1, lines.join('\n'));
      const chain = lines[0].match(/\[(.*)\]$/)[1].split(', ').reverse();
      return chain.find((hop, position) => position === 2 || !proxies.includes(hop));
    };
    await check({ send, sendFrom, seen, countedAs, address, tunnel, besideTunnel, besideWeb, tunnelNetwork });
  } finally {
    if (names.length) await docker('rm', '--force', ...names).catch(() => {});
    await docker('network', 'rm', network, `${network}-tunnel`).catch(() => {});
    rmSync(dir, { recursive: true, force: true });
  }
}

// Set CI=1 to run these on a computer with Docker and OpenSSL.
describe('a lost answer', { concurrency: true, skip: !process.env.CI && 'needs Docker' }, () => {
  // Testing's ingress has no published port, so the test stands in for the tunnel there. On Production it does not.
  for (const [ingress, isTunnel] of [['nginx/testing.conf', true], ['nginx/https.conf.template', false]]) {
    test(`${ingress}: a Google callback reaches one gateway once`, { timeout: 120_000 }, () =>
      stack(ingress, async ({ send, seen }) => {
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
        assert.equal(chain.length, 3, callbacks[0]);
        assert.ok(!chain.includes('198.51.100.9'), callbacks[0]);
        // Only the Cloudflare tunnel is believed. Anyone else could send this header.
        assert.equal(chain[0] === '203.0.113.7', isTunnel, callbacks[0]);
      }));

    test(`${ingress}: a review archive reaches one gateway once`, { timeout: 120_000 }, () =>
      stack(ingress, async ({ send, seen }) => {
        // A fresh stack is essential: the callback/read scenario marks both upstreams
        // unavailable for fail_timeout, so a later DELETE there may never be dispatched.
        const review = '/api/reviews/019af234-5100-7000-8d00-000000000003';
        const visitor = { 'CF-Connecting-IP': '203.0.113.7', 'X-Forwarded-For': '198.51.100.9' };
        assert.equal(await send(review, visitor, 'DELETE'), 502);
        await wait(1_000);
        const archives = await seen(review);
        assert.equal(archives.length, 1, archives.join('\n'));
        assert.match(archives[0], /^seen DELETE /);
      }));
  }

  test('Production counts visitors by the address from the tunnel, and by nobody else\'s', { timeout: 120_000 }, () =>
    stack('nginx/https.conf.template', async net => {
      const claims = ['203.0.113.7', '203.0.113.8'];
      const headers = claim => ({ 'CF-Connecting-IP': claim, 'X-Forwarded-For': claim });
      /** Send two requests that claim to be two visitors, and return what the gateway counts them as. */
      const counted = async (source, request) => {
        const results = [];
        for (const [index, claim] of claims.entries()) {
          const uri = `/api/counted/${source}/${index}`;
          assert.equal(Number(await request(uri, headers(claim))), 204, uri);
          results.push(uri);
        }
        await wait(1_000);
        return Promise.all(results.map(net.countedAs));
      };
      const through = (container, origin) => (uri, sent) => net.sendFrom(container, origin + uri, sent);
      const twice = value => [value, value];

      assert.deepEqual(await counted('tunnel', through(net.tunnel, 'https://nginx:8443')), claims);

      const direct = await counted('direct', net.send);
      assert.equal(direct[0], direct[1], 'a direct visitor chose the address');
      assert.ok(!claims.includes(direct[0]), direct[0]);

      const besideWeb = twice(await net.address(net.besideWeb));
      assert.deepEqual(await counted('edge', through(net.besideWeb, 'https://nginx:8443')), besideWeb);
      assert.deepEqual(await counted('web', through(net.besideWeb, 'http://web:8080')), besideWeb);
      assert.deepEqual(await counted('beside-tunnel', through(net.besideTunnel, 'https://nginx:8443')),
        twice(await net.address(net.besideTunnel, net.tunnelNetwork)));
    }));
});
