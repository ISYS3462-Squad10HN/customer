import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { once } from 'node:events';
import { createServer } from 'node:http';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';
import { gzipSync } from 'node:zlib';

const run = promisify(execFile);
const checker = fileURLToPath(new URL('./web-release.cjs', import.meta.url));
const tag = 'web/v0.0.3';
const revision = '127a9c9000000000000000000000000000000000';
const published = '2026-12-21T00:15:00Z';

async function listen(t, handler) {
  const requests = [];
  const server = createServer((req, res) => {
    requests.push(`${req.method} ${req.url}`);
    handler(req, res);
  });
  server.on('upgrade', (req, socket) => {
    requests.push('Upgrade ' + req.url);
    socket.destroy();
  });
  server.listen(0, '127.0.0.1');
  t.after(() => new Promise((resolve) => server.close(resolve)));
  await once(server, 'listening');
  return { origin: `http://127.0.0.1:${server.address().port}`, requests };
}

function releasePage({
  visibleDate = '21 Dec 2026',
  dateTime = '2026-12-21',
  css = '',
  extra = '',
} = {}) {
  return `<!doctype html>
    <meta charset="utf-8">
    <style>${css}</style>
    <h1 hidden>Release history</h1>
    <p class="web-build">Web v0.0.3 · Build <code>127a9c90</code></p>
    <ol aria-label="Web releases">
      <li><strong>v0.0.3</strong> <time datetime="${dateTime}">${visibleDate}</time></li>
      <li><strong>v0.0.2</strong> <time datetime="2026-12-20">20 Dec 2026</time></li>
    </ol>
    <footer class="portal-footer__version">
      <span>Web v0.0.3</span><a href="/releases">Release history</a>
    </footer>
    ${extra}
    <script src="/app.js"></script>`;
}

function serveRelease(req, res, page) {
  if (req.url === '/releases') {
    res.setHeader('Content-Type', 'text/html; charset=utf-8');
    res.end(page);
  } else if (req.url === '/app.js') {
    res.setHeader('Content-Type', 'text/javascript');
    res.setHeader('Content-Encoding', 'gzip');
    res.end(
      gzipSync(`
      fetch('/probe', { method: 'HEAD' }).then((response) => {
        if (response.ok) document.querySelector('h1').hidden = false;
      });
    `),
    );
  } else if (req.url === '/probe' && req.method === 'HEAD') {
    res.writeHead(204).end();
  } else {
    res.writeHead(404).end();
  }
}

async function check(origin, expected = [tag, revision, published]) {
  try {
    return {
      code: 0,
      ...(await run(process.execPath, [checker, origin, ...expected], {
        timeout: 30000,
      })),
    };
  } catch (error) {
    if (typeof error.code !== 'number') throw error;
    return { code: error.code, stdout: error.stdout, stderr: error.stderr };
  }
}

test('accepts visible UTC release evidence and same-origin GET and HEAD at both widths', async (t) => {
  const server = await listen(t, (req, res) =>
    serveRelease(req, res, releasePage()),
  );
  const result = await check(server.origin);
  assert.equal(result.code, 0, result.stderr);
  assert.match(
    result.stdout,
    /^390 web\/v0\.0\.3 127a9c90 2026-12-21 verified$/m,
  );
  assert.match(
    result.stdout,
    /^1440 web\/v0\.0\.3 127a9c90 2026-12-21 verified$/m,
  );
  for (const request of ['GET /releases', 'GET /app.js', 'HEAD /probe']) {
    assert.equal(
      server.requests.filter((entry) => entry === request).length,
      2,
      request,
    );
  }
});

for (const [name, page] of [
  [
    'a visible Pacific date with the correct datetime',
    { visibleDate: '20 Dec 2026' },
  ],
  [
    'a wrong datetime with the correct visible UTC date',
    { dateTime: '2026-12-20' },
  ],
  [
    'a hidden footer version',
    { css: '.portal-footer__version span { display: none; }' },
  ],
  [
    'a hidden footer link',
    { css: '.portal-footer__version a { visibility: hidden; }' },
  ],
  ['an invisible short revision', { css: '.web-build { opacity: 0; }' }],
  [
    'a hidden latest version',
    { css: 'li:first-child strong { display: none; }' },
  ],
  ['a hidden latest date', { css: 'li:first-child time { display: none; }' }],
]) {
  test(`rejects ${name}`, async (t) => {
    const server = await listen(t, (req, res) =>
      serveRelease(req, res, releasePage(page)),
    );
    const result = await check(server.origin);
    assert.equal(result.code, 1, result.stdout);
    assert.match(result.stderr, /Web release check failed/);
  });
}

test('rejects a mismatched release tag or source revision', async (t) => {
  const server = await listen(t, (req, res) =>
    serveRelease(req, res, releasePage()),
  );
  for (const expected of [
    ['web/v0.0.4', revision, published],
    [tag, 'f'.repeat(40), published],
  ]) {
    const result = await check(server.origin, expected);
    assert.equal(result.code, 1, result.stdout);
  }
});

test('blocks a same-origin POST and an external image before either reaches a server', async (t) => {
  const external = await listen(t, (_req, res) => res.writeHead(204).end());
  const page = releasePage({
    extra: `<script>fetch('/mutation', { method: 'POST' }).catch(() => {});</script>
      <img src="${external.origin}/pixel" alt="">`,
  });
  const server = await listen(t, (req, res) => serveRelease(req, res, page));
  const result = await check(server.origin);
  assert.deepEqual(
    {
      posts: server.requests.filter((entry) => entry === 'POST /mutation')
        .length,
      external: external.requests,
    },
    { posts: 0, external: [] },
  );
  assert.equal(result.code, 1, result.stdout);
  assert.match(result.stderr, /disallowed request method/);
  assert.match(result.stderr, /cross-origin request/);
  assert.doesNotMatch(result.stdout, /verified/);
});

for (const path of ['/releases', '/redirect.png']) {
  test(`blocks an external redirect from ${path} before it reaches the destination`, async (t) => {
    const external = await listen(t, (_req, res) => res.writeHead(204).end());
    const page = releasePage({ extra: '<img src="/redirect.png" alt="">' });
    const server = await listen(t, (req, res) => {
      if (req.url === path) {
        res
          .writeHead(302, { Location: `${external.origin}/redirect-target` })
          .end();
      } else {
        serveRelease(req, res, page);
      }
    });
    const result = await check(server.origin);
    assert.deepEqual(external.requests, []);
    assert.equal(
      server.requests.filter((entry) => entry === `GET ${path}`).length,
      1,
    );
    assert.equal(result.code, 1, result.stdout);
    assert.match(result.stderr, /redirect response/);
    assert.doesNotMatch(result.stdout, /verified/);
  });
}

test('blocks a WebSocket before its upgrade request reaches the server', async (t) => {
  const page = releasePage({
    extra:
      "<script>new WebSocket('ws://' + location.host + '/socket');</script>",
  });
  const server = await listen(t, (req, res) => serveRelease(req, res, page));
  const result = await check(server.origin);
  assert.equal(
    server.requests.filter((entry) => entry === 'Upgrade /socket').length,
    0,
  );
  assert.equal(result.code, 1, result.stdout);
  assert.match(result.stderr, /WebSocket request/);
  assert.doesNotMatch(result.stdout, /verified/);
});
