import { execFileSync } from 'node:child_process';
import { appendFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { javaModules } from '../ci/plan.mjs';

const components = new Map([...javaModules.map(unit => [unit.name, unit.path]), ['web', 'apps/web']]);
const sha = /^[0-9a-f]{40}$/;

export function parseReleaseTag(tag) {
  const match = /^([a-z-]+)\/(v(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*))$/.exec(tag);
  if (!match || !components.has(match[1])) throw new Error('Expected a release tag of the form component/vX.Y.Z');
  return { component: match[1], version: match[2] };
}

export function affectsRelease(component, paths) {
  const root = components.get(component);
  if (!root) throw new Error('Unknown release component: ' + component);
  return paths.some(file => {
    if (file === '.dockerignore' || file === '.gitattributes') return true;
    if (component === 'web') {
      return /^(infra\/docker\/web\.Dockerfile(?:\.dockerignore)?|infra\/docker\/web\.conf)$/.test(file) ||
        (file.startsWith(root + '/') && !/(?:^|\/)(?:__tests__|tests?)\/|\.(?:test|spec)\.[^/]+$|\.md$/i.test(file));
    }
    return file === 'pom.xml' || file.startsWith('.mvn/') ||
      /^infra\/docker\/service\.Dockerfile(?:\.dockerignore)?$/.test(file) ||
      file === root + '/pom.xml' || file.startsWith(root + '/src/main/');
  });
}

export function versionAdvances(previous, next) {
  const parts = value => value.slice(1).split('.').map(BigInt);
  const earlier = parts(previous);
  const later = parts(next);
  const index = earlier.findIndex((number, i) => number !== later[i]);
  return index !== -1 && later[index] > earlier[index];
}

function git(cwd, args) {
  return execFileSync('git', args, { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 16 * 1024 * 1024 });
}

export function releaseChange(component, base, revision, cwd = process.cwd()) {
  if (!sha.test(revision) || (base && !sha.test(base))) throw new Error('Invalid deployment revision.');
  if (!base) return true;
  try {
    git(cwd, ['merge-base', '--is-ancestor', base, revision]);
  } catch {
    throw new Error('The tagged commit must descend from the deployed component revision.');
  }
  const paths = git(cwd, ['diff', '--name-only', '--no-ext-diff', '--no-renames', '-z', base, revision, '--']);
  return affectsRelease(component, paths.split('\0').filter(Boolean));
}

function output(values) {
  const lines = Object.entries(values).map(([key, value]) => key + '=' + value + '\n').join('');
  appendFileSync(process.env.GITHUB_OUTPUT, lines);
  console.log(lines.trimEnd());
}

function main() {
  const { RELEASE_TAG, GITHUB_SHA, GITHUB_REPOSITORY, COMPONENT, DEPLOYED_SHA } = process.env;
  if (process.argv[2] === 'identify') {
    const { component, version } = parseReleaseTag(RELEASE_TAG);
    const [owner, repository] = GITHUB_REPOSITORY.toLowerCase().split('/');
    git(process.cwd(), ['merge-base', '--is-ancestor', GITHUB_SHA, 'origin/main']);
    output({ component, version, package: repository + '-' + component, image: 'ghcr.io/' + owner + '/' + repository + '-' + component });
    return;
  }
  const changed = releaseChange(COMPONENT, DEPLOYED_SHA, GITHUB_SHA);
  const { PREVIOUS_VERSION, VERSION } = process.env;
  if (changed && PREVIOUS_VERSION && !versionAdvances(PREVIOUS_VERSION, VERSION)) {
    throw new Error('The version must advance from the last successful component deployment.');
  }
  output({ changed });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
