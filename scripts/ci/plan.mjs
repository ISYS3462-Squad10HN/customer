import { appendFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';

const modules = [
  ['identity-service', 'services'],
  ['discovery-service', 'services'],
  ['commerce-service', 'services'],
  ['event-service', 'services'],
  ['review-service', 'services'],
  ['api-gateway', 'infra'],
  ['discovery-server', 'infra'],
].map(([name, root]) => ({ name, path: root + '/' + name }));

const notes = /(?:^|\/)(?:AGENTS|CONTEXT|README|BOOTSTRAP|CONTRIBUTING|CLAUDE|GEMINI)\.md$/;
const rootInputs = new Set(['.dockerignore', '.gitattributes']);
const mavenInputs = new Set(['pom.xml', 'mvnw', 'mvnw.cmd']);
const webRuntime = new Set(['infra/docker/web.Dockerfile', 'infra/docker/web.conf']);
const composeInputs = new Set(['infra/compose.dev.yml', 'infra/smoke-stack.sh', 'infra/.env.dev.example']);
const webDependencyInputs = new Set(['package.json', 'package-lock.json', 'npm-shrinkwrap.json', '.npmrc', '.node-version']);

export function select(paths, mode = 'diff') {
  if (!['diff', 'full', 'advisory'].includes(mode)) {
    throw new Error('Unexpected CI mode: ' + mode);
  }

  const java = new Map();
  let web = false;
  let webTests = false;
  let audit = mode !== 'diff';
  let stack = mode === 'full';

  function selectJava(unit, verify) {
    java.set(unit.name, { ...unit, verify: verify || java.get(unit.name)?.verify === true });
  }

  function selectAll() {
    for (const unit of modules) selectJava(unit, true);
    web = true;
    webTests = true;
    audit = true;
    stack = true;
  }

  if (mode === 'full') selectAll();
  if (mode !== 'diff') return { java: [...java.values()], web, webTests, audit, stack };

  for (const file of paths) {
    if (notes.test(file) || /^(docs|architecture|verification|frontend)\//.test(file)) continue;
    if (rootInputs.has(file) || /^(scripts\/ci\/|\.github\/(?:workflows|actions)\/|contracts\/|api-contract\/)/.test(file)) {
      selectAll();
      continue;
    }
    if (mavenInputs.has(file) || file.startsWith('.mvn/')) {
      for (const unit of modules) selectJava(unit, true);
      stack = true;
      continue;
    }
    if (file === 'infra/docker/service.Dockerfile' || file === 'infra/docker/service.Dockerfile.dockerignore') {
      for (const unit of modules) selectJava(unit, false);
      continue;
    }
    if (webRuntime.has(file) || file === 'infra/docker/web.Dockerfile.dockerignore') {
      web = true;
      continue;
    }
    if (composeInputs.has(file)) {
      stack = true;
      continue;
    }
    if (file.startsWith('apps/web/')) {
      web = true;
      webTests = true;
      if (webDependencyInputs.has(file.slice('apps/web/'.length))) audit = true;
      continue;
    }
    const unit = modules.find(module => file.startsWith(module.path + '/'));
    if (unit) {
      selectJava(unit, true);
      if (unit.path.startsWith('infra/') || /\/(?:adapters|contracts|api)\//.test(file)) stack = true;
      continue;
    }
    if (file === '.gitignore' || file.startsWith('.github/')) continue;

    // New runtime paths and shared inputs get full coverage until their owner is defined here.
    selectAll();
  }

  return { java: [...java.values()], web, webTests, audit, stack };
}

export function checkGate(plan, results) {
  if (results.plan !== 'success') throw new Error('Change planning did not succeed.');
  const expected = {
    java: plan.java.length > 0,
    web: plan.web || plan.audit,
    stack: plan.stack,
  };
  const rejected = Object.entries(expected).filter(([job, selected]) =>
    results[job] !== (selected ? 'success' : 'skipped'));
  if (rejected.length) {
    throw new Error(rejected.map(([job, selected]) =>
      job + ': expected ' + (selected ? 'success' : 'skipped') + ', got ' + results[job]).join('; '));
  }
}

export function changedPaths(base, cwd = process.cwd()) {
  if (!/^[a-f0-9]{40}$/i.test(base ?? '') || /^0{40}$/.test(base)) return null;
  try {
    const names = execFileSync('git', ['diff', '--no-ext-diff', '--no-renames', '--name-only', '-z', base, 'HEAD', '--'], {
      cwd,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
      maxBuffer: 16 * 1024 * 1024,
    });
    return names.split('\0').filter(Boolean);
  } catch {
    // Missing history is possible on new branches and force-pushes.
    return null;
  }
}

function publish(plan) {
  const entries = Object.entries({ ...plan, plan }).map(([key, value]) => key + '=' + JSON.stringify(value) + '\n');
  if (process.env.GITHUB_OUTPUT) appendFileSync(process.env.GITHUB_OUTPUT, entries.join(''));
  console.log(JSON.stringify(plan, null, 2));
}

function main() {
  if (process.argv[2] === '--gate') {
    const jobs = JSON.parse(process.env.CI_RESULTS);
    const results = Object.fromEntries(Object.entries(jobs).map(([job, value]) => [job, value.result]));
    if (results.plan !== 'success') throw new Error('Change planning did not succeed.');
    checkGate(JSON.parse(process.env.CI_PLAN), results);
    console.log('Selected jobs succeeded and unselected jobs were skipped.');
    return;
  }
  if (process.env.CI_EVENT === 'schedule') {
    publish(select([], 'advisory'));
    return;
  }
  const paths = changedPaths(process.env.CI_BASE);
  publish(paths === null || process.env.CI_EVENT === 'workflow_dispatch' ? select([], 'full') : select(paths));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
