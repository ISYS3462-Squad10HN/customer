import { appendFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

// Build display only. Neither this public boolean nor a published image
// authorizes an Identity configuration change or proves backend readiness.
export function googleSignInEnabled(env) {
  // Incompatible rollout requests must not leak one environment into the other.
  if (env.GOOGLE_TESTING_INPUT === 'true' && env.GOOGLE_PRODUCTION_INPUT === 'true') return false;
  const testing = env.GOOGLE_TESTING_INPUT === 'true' &&
    env.GOOGLE_REF === 'refs/heads/main' && env.GOOGLE_REF_PROTECTED === 'true' &&
    ['push', 'workflow_dispatch'].includes(env.GOOGLE_EVENT);
  if (testing) return env.GOOGLE_TESTING_SIGN_IN === 'true';

  // The existing release caller validates the component tag and main ancestry
  // before passing the raw opt-in. Actions string equality is case-insensitive;
  // only the exact lowercase string here permits a Production display build.
  const production = env.GOOGLE_EVENT === 'release' && env.GOOGLE_ACTION === 'published' &&
    env.GOOGLE_PRERELEASE === 'false' && env.GOOGLE_COMPONENT === 'web' &&
    env.GOOGLE_TESTING_INPUT === 'false' &&
    /^refs\/tags\/web\/v(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)$/.test(env.GOOGLE_REF ?? '');
  return production && env.GOOGLE_PRODUCTION_INPUT === 'true';
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  if (!process.env.GITHUB_OUTPUT) throw new Error('GITHUB_OUTPUT is required');
  appendFileSync(process.env.GITHUB_OUTPUT, `enabled=${googleSignInEnabled(process.env)}\n`);
}
