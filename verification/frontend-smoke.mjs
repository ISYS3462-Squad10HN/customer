// Node 26. Run from the repository root. See 117-frontend.md.
import { createHash } from 'node:crypto';
import { readFile, readdir } from 'node:fs/promises';
import { join, basename } from 'node:path';

const city = 'city=Seoul&country=KR&cityCode=KR-SEL';
const links = [
  '/',
  '/releases',
  '/sign-in',
  '/forgot-password',
  '/search?' + city,
  '/providers/demo/rooms?cityCode=KR-SEL',
  '/providers/demo/rooms/1?cityCode=KR-SEL',
  '/checkout',
  '/trips',
  '/trips/demo',
  '/account/premium',
  '/events',
  '/events/favourites',
  '/inbox',
  '/admin/events',
  '/admin/events/demo/edit',
];

function check(ok, message) {
  if (!ok) throw new Error(message);
}

// This flags a few common server-only markers. Never print a matched value.
export async function inspectBuild(directory) {
  const names = await readdir(directory, { recursive: true });
  const markers =
    /-----BEGIN (?:[A-Z]+ )?PRIVATE KEY-----|\b(?:sk|rk)_(?:live|test)_[a-zA-Z0-9]+|\bwhsec_[a-zA-Z0-9]+|(?:jdbc:)?postgres(?:ql)?:\/\/[^/\s:]+:[^@\s]+@/;
  for (const name of names) {
    check(
      !/^(?:\.env(?:\..*)?|.*\.(?:pem|key|p12|jks))$/i.test(basename(name)),
      'Unexpected server configuration file in dist',
    );
    if (/\.(?:html|js|mjs|css|json|map|txt|svg)$/i.test(name)) {
      check(!markers.test(await readFile(join(directory, name), 'utf8')), 'Server credential marker in dist');
    }
  }
  const html = await readFile(join(directory, 'index.html'), 'utf8');
  const files = [...html.matchAll(/(?:src|href)="(\/assets\/[\w.-]+\.(?:js|css))"/g)].map((m) => m[1]);
  check(
    files.some((f) => f.endsWith('.js')) && files.some((f) => f.endsWith('.css')),
    'Missing JS or CSS entry',
  );
  // A stylesheet outside /assets has no hash in its name, so the server must let it change.
  const styles = new Set([...html.matchAll(/href="(\/[\w.-]+\.css)"/g)].map((m) => m[1]));
  const assets = new Map();
  for (const file of [...files, ...styles])
    assets.set(
      file,
      await readFile(join(directory, file.slice(1))).catch((error) => {
        throw new Error((error.code === 'ENOENT' ? 'Missing' : 'Unreadable') + ' build file ' + file);
      }),
    );
  return { html, assets, styles, hash: createHash('sha256').update(html).digest('hex') };
}

export async function checkPortal(build, origin, mode = 'search') {
  const base = new URL(origin);
  const local = ['localhost', '127.0.0.1', '[::1]'].includes(base.hostname);
  check(
    (base.protocol === 'https:' || (base.protocol === 'http:' && local)) &&
      !base.username &&
      !base.password &&
      base.pathname === '/' &&
      !base.search &&
      !base.hash,
    'Provide an HTTPS origin without credentials, path or query. HTTP is limited to loopback.',
  );
  check(['search', 'e2e'].includes(mode), 'Choose search or e2e');
  async function get(path, status = 200) {
    const response = await fetch(new URL(path, base), {
      redirect: 'manual',
      credentials: 'omit',
      signal: AbortSignal.timeout(10000),
    });
    check(response.status === status, path + ' returned HTTP ' + response.status);
    return response;
  }
  check((await (await get('/healthz')).text()).trim() === 'ok', 'Unexpected web health reply');
  for (const path of links) {
    const response = await get(path);
    check(
      response.headers.get('content-type')?.startsWith('text/html') && (await response.text()) === build.html,
      'Different HTML shell at ' + path,
    );
    check(/\bno-cache\b/.test(response.headers.get('cache-control')), 'Shell may be stale at ' + path);
  }
  for (const [path, bytes] of build.assets) {
    const response = await get(path);
    const type = response.headers.get('content-type') ?? '';
    check(
      path.endsWith('.js') ? /javascript/.test(type) : type.startsWith('text/css'),
      'Incorrect type at ' + path,
    );
    const cache = response.headers.get('cache-control');
    check(
      build.styles.has(path) ? /\bno-cache\b/.test(cache) : /\bimmutable\b/.test(cache),
      build.styles.has(path) ? 'Stylesheet may be stale at ' + path : 'Missing immutable caching at ' + path,
    );
    check(Buffer.from(await response.arrayBuffer()).equals(bytes), 'Asset differs from build at ' + path);
  }
  await (await get('/assets/roomscanner-missing-smoke.js', 404)).body?.cancel();

  const path = mode === 'e2e' ? '/api/v1/_e2e/readiness' : '/api/providers/search?' + city;
  const response = await get(path);
  check(response.headers.get('content-type')?.includes('application/json'), 'Gateway did not return JSON');
  const data = await response.json();
  if (mode === 'e2e') {
    check(data?.status === 'UP', 'Test readiness failed');
  } else {
    check(
      Array.isArray(data?.items) &&
        typeof data.hasMore === 'boolean' &&
        (data.hasMore
          ? data.items.length > 0 && typeof data.nextCursor === 'string' && data.nextCursor.length > 0
          : data.nextCursor === null),
      'Unexpected provider search page',
    );
  }
  return { links: links.length, assets: build.assets.size, gateway: mode };
}

if (import.meta.main) {
  try {
    const [, , directory, origin, mode] = process.argv;
    check(
      directory && process.argv.length <= 5,
      'Usage: node verification/frontend-smoke.mjs apps/web/dist [origin [search|e2e]]',
    );
    const build = await inspectBuild(directory);
    console.log('Local shell SHA-256', build.hash);
    if (origin) console.log('Origin checks passed', await checkPortal(build, origin, mode));
    else console.log('Local artifact only. No deployment checked.');
  } catch (error) {
    console.error('Smoke check failed.', error.message);
    process.exitCode = 1;
  }
}
