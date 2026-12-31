import { appendFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

// Public client configuration only. Never use a Testing scope in a release,
// or pass the configured scopes into a pull-request bundle.
export function mediaInputs(env) {
  const testing = env.MEDIA_TESTING === 'true' &&
    env.MEDIA_REF === 'refs/heads/main' && env.MEDIA_REF_PROTECTED === 'true' &&
    ['push', 'workflow_dispatch'].includes(env.MEDIA_EVENT);
  const release = env.MEDIA_EVENT === 'release' && env.MEDIA_TESTING !== 'true';
  if (!testing && !release) return { local: '', shared: '' };
  const prefix = testing ? 'TESTING' : 'PRODUCTION';

  function scope(value) {
    if (!value || typeof value !== 'object' || Array.isArray(value) ||
        Object.keys(value).sort().join(',') !== 'origin,pathPrefix') {
      throw new Error('Invalid public room-media scope');
    }
    const { origin, pathPrefix } = value;
    if (typeof origin !== 'string' || typeof pathPrefix !== 'string' ||
        !URL.canParse(origin) || !pathPrefix.startsWith('/') || !pathPrefix.endsWith('/')) {
      throw new Error('Invalid public room-media scope');
    }
    const url = new URL(origin);
    const path = new URL(pathPrefix, origin);
    if (url.protocol !== 'https:' || url.origin !== origin ||
        path.origin !== origin || path.pathname !== pathPrefix || path.search || path.hash ||
        /%2f|%5c/i.test(path.pathname)) {
      throw new Error('Invalid public room-media scope');
    }
    return { origin, pathPrefix };
  }

  function read(name, shared = false) {
    const raw = env[`${prefix}_${name}`];
    if (!raw) return '';
    try {
      const value = JSON.parse(raw);
      if (!shared) return JSON.stringify(scope(value));
      if (!value || typeof value !== 'object' || Array.isArray(value)) {
        throw new Error('Invalid public room-media owner map');
      }
      return JSON.stringify(Object.fromEntries(Object.entries(value).map(([owner, entry]) => {
        if (!/^[A-Za-z0-9_-]+$/.test(owner)) throw new Error('Invalid public room-media owner');
        return [owner, scope(entry)];
      })));
    } catch {
      // Never echo the configured value (even if an operator accidentally enters a secret).
      throw new Error(`Invalid ${prefix}_${name}; use only public HTTPS origin/path scopes`);
    }
  }
  return { local: read('LOCAL_MEDIA_SCOPE'), shared: read('SHARED_MEDIA_SCOPES', true) };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  if (!process.env.GITHUB_OUTPUT) throw new Error('GITHUB_OUTPUT is required');
  const { local, shared } = mediaInputs(process.env);
  appendFileSync(process.env.GITHUB_OUTPUT, `local=${local}\nshared=${shared}\n`);
}
