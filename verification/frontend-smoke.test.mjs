import assert from 'node:assert/strict';
import { once } from 'node:events';
import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { checkPortal, inspectBuild } from './frontend-smoke.mjs';

async function fixture(t) {
  const dir = await mkdtemp(join(tmpdir(), 'portal-smoke-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  await mkdir(join(dir, 'assets'));
  await writeFile(
    join(dir, 'index.html'),
    '<script src="/assets/app.js"></script><link href="/assets/app.css">',
  );
  await writeFile(join(dir, 'assets/app.js'), 'void 0;');
  await writeFile(join(dir, 'assets/app.css'), 'body {}');
  return dir;
}

test('rejects a server configuration file and a credential marker without printing values', async (t) => {
  const dir = await fixture(t);
  await writeFile(join(dir, 'assets/app.js'), 'const value = "sk_test_synthetic";');
  await assert.rejects(inspectBuild(dir), { message: 'Server credential marker in dist' });
  await writeFile(join(dir, 'assets/app.js'), 'void 0;');
  await writeFile(join(dir, 'assets/.env.staging'), '');
  await assert.rejects(inspectBuild(dir), /server configuration/);
});

test('refuses nonlocal HTTP and credentials before any requests', async () => {
  for (const url of [
    'http://example.invalid',
    'https://name:pwd@example.invalid',
    'https://example.invalid/?token=x',
  ]) {
    await assert.rejects(checkPortal({}, url), /HTTPS origin/);
  }
});

test('checks the release files and distinguishes gateway errors from a working SPA', async (t) => {
  const build = await inspectBuild(await fixture(t));
  let fault;
  const server = createServer((req, res) => {
    assert.equal(req.method, 'GET');
    assert.equal(req.headers.cookie, undefined);
    const url = req.url;
    if (url === '/releases' && fault === 'history') return res.end('stale');
    if (url === '/healthz') return res.end('ok\n');
    if (url === '/trips/demo' && fault === 'stale') return res.end('stale');
    if (build.assets.has(url)) {
      res.setHeader('Content-Type', url.endsWith('.js') ? 'text/javascript' : 'text/css');
      res.setHeader('Cache-Control', 'public, max-age=31536000, immutable');
      return res.end(fault === 'asset' ? 'previous release' : build.assets.get(url));
    }
    if (url.startsWith('/assets/') && fault !== 'missing') return res.writeHead(404).end();
    if (url.startsWith('/api/') && fault !== 'shell') {
      if (fault === 'outage') return res.writeHead(503).end();
      if (fault === 'redirect') return res.writeHead(302, { Location: '/' }).end();
      res.setHeader('Content-Type', 'application/json');
      if (url === '/api/v1/_e2e/readiness') return res.end(JSON.stringify({ status: 'UP' }));
      assert.equal(url, '/api/providers/search?city=Seoul&country=KR&cityCode=KR-SEL');
      return res.end(JSON.stringify({ items: [], hasMore: fault === 'malformed', nextCursor: null }));
    }
    res.setHeader('Content-Type', 'text/html');
    res.setHeader('Cache-Control', 'no-cache');
    res.end(build.html);
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => server.close());
  const origin = 'http://127.0.0.1:' + server.address().port;
  assert.deepEqual(await checkPortal(build, origin), { links: 16, assets: 2, gateway: 'search' });
  assert.equal((await checkPortal(build, origin, 'e2e')).gateway, 'e2e');
  for (const [name, reason] of Object.entries({
    history: /Different HTML shell at .*releases/,
    stale: /Different HTML shell/,
    asset: /Asset differs/,
    missing: /missing-smoke.js returned HTTP 200/,
    outage: /HTTP 503/,
    redirect: /HTTP 302/,
    shell: /did not return JSON/,
    malformed: /Unexpected provider/,
  })) {
    fault = name;
    await assert.rejects(checkPortal(build, origin), reason);
  }
});
