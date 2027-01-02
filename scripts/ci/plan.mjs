import { appendFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';

export const javaModules = [
  ['identity-service', 'services'],
  ['discovery-service', 'services'],
  ['commerce-service', 'services'],
  ['event-service', 'services'],
  ['notification-service', 'services'],
  ['review-service', 'services'],
  ['api-gateway', 'infra'],
  ['service-registry', 'infra'],
].map(([name, root]) => ({ name, path: root + '/' + name }));

const notes = /(?:^|\/)(?:AGENTS|CONTEXT|README|BOOTSTRAP|CONTRIBUTING|CLAUDE|GEMINI)\.md$/;
const rootInputs = new Set(['.dockerignore', '.gitattributes']);
const mavenInputs = new Set(['pom.xml', 'mvnw', 'mvnw.cmd']);
const webRuntime = new Set(['infra/docker/web.Dockerfile', 'infra/docker/web.conf']);
const composeInputs = new Set(['infra/compose.dev.yml', 'infra/compose.deploy.yml', 'infra/compose.vm.yml', 'infra/compose.ingress.yml', 'infra/compose.tunnel.yml', 'infra/compose.e2e.yml', 'infra/compose.watch.yml', 'infra/compose.performance.yml', 'infra/smoke-stack.sh', 'infra/.env.dev.example']);
const webDependencyInputs = new Set(['package.json', 'package-lock.json', 'npm-shrinkwrap.json', '.npmrc', '.node-version']);

export function select(paths, mode = 'diff') {
  if (!['diff', 'full'].includes(mode)) {
    throw new Error('Unexpected CI mode: ' + mode);
  }

  const java = new Map();
  let web = false;
  let webTests = false;
  let audit = false;
  let registryAuth = false;

  function selectJava(unit, verify) {
    java.set(unit.name, { ...unit, verify: verify || java.get(unit.name)?.verify === true });
  }

  function selectAll() {
    for (const unit of javaModules) selectJava(unit, true);
    web = true;
    webTests = true;
    audit = true;
  }

  const result = () => ({
    java: [...java.values()].map(unit => registryAuth && unit.name === 'api-gateway'
      ? { ...unit, registryAuth: true } : unit), web, webTests, audit,
  });
  if (mode === 'full') {
    selectAll();
    registryAuth = true;
    return result();
  }

  for (const file of paths) {
    if (file.startsWith('services/registry-client-security/')
      || file === 'scripts/ci/verify-registry-auth.py'
      || file === 'scripts/ci/registry-password-log.test.mjs') registryAuth = true;
    if (file === 'CHANGELOG.md' || notes.test(file) || /^(docs|architecture|verification)\//.test(file)) continue;
    if (rootInputs.has(file) || /^(scripts\/ci\/|\.github\/(?:workflows|actions)\/|contracts\/|api-contract\/)/.test(file)) {
      selectAll();
      continue;
    }
    if (file.startsWith('services/engagement-mtls/')) {
      for (const unit of javaModules) if (['event-service', 'notification-service'].includes(unit.name)) selectJava(unit, true);
      continue;
    }
    if (file.startsWith('services/registry-client-security/')) {
      for (const unit of javaModules) if (unit.name !== 'service-registry') selectJava(unit, true);
      continue;
    }
    if (mavenInputs.has(file) || file.startsWith('.mvn/')) {
      for (const unit of javaModules) selectJava(unit, true);
      continue;
    }
    if (file === 'infra/docker/service.Dockerfile' || file === 'infra/docker/service.Dockerfile.dockerignore') {
      for (const unit of javaModules) selectJava(unit, false);
      continue;
    }
    if (webRuntime.has(file) || file === 'infra/docker/web.Dockerfile.dockerignore') {
      web = true;
      continue;
    }
    if (composeInputs.has(file) || file.endsWith('.local.Dockerfile') || /^(infra\/(?:data|e2e|nginx)\/|performance\/)/.test(file)) {
      continue;
    }
    if (['apps/web/src/features/discovery/fixtures/markets.tsv', 'apps/web/src/features/discovery/fixtures/branches.tsv'].includes(file)) {
      selectJava(javaModules.find(unit => unit.name === 'discovery-service'), true);
    }
    if (file.startsWith('apps/web/')) {
      web = true;
      webTests = true;
      if (webDependencyInputs.has(file.slice('apps/web/'.length))) audit = true;
      continue;
    }
    const unit = javaModules.find(module => file.startsWith(module.path + '/'));
    if (unit) {
      selectJava(unit, true);
      continue;
    }
    if (file === '.gitignore' || file.startsWith('.github/')) continue;

    // New runtime paths and shared inputs get full coverage until their owner is defined here.
    selectAll();
  }

  return result();
}

export function selectComponent(component) {
  if (component === 'web') return { java: [], web: true, webTests: true, audit: true };
  const unit = javaModules.find(module => module.name === component);
  if (!unit) throw new Error('Unknown release component: ' + component);
  return { java: [{ ...unit, verify: true }], web: false, webTests: false, audit: false };
}

function expectedJobs(plan) {
  return {
    java: plan.java.length > 0,
    web: plan.web || plan.audit,
    images: plan.web || plan.java.length > 0,
  };
}

export function gateSummary(plan, results, env = process.env) {
  const sha = key => /^[a-f0-9]{40}$/i.test(env[key] ?? '') ? `\`${env[key]}\`` : 'not available';
  const status = job => {
    const result = results[job];
    return ['success', 'failure', 'skipped', 'cancelled'].includes(result) ? result : 'unavailable';
  };
  const selection = plan ? expectedJobs(plan) : null;
  const rows = [
    '| Change planner | Run | ' + status('plan') + ' |',
    ...['java', 'web', 'images'].map((job, index) => {
      const labels = ['Java modules', 'Frontend checks', 'Image scan'];
      const scope = selection ? selection[job] ? 'Run' : 'Not selected' : 'Unknown (planner failed)';
      return `| ${labels[index]} | ${scope} | ${status(job)} |`;
    }),
  ];
  const modules = plan?.java.map(unit => {
    const name = javaModules.find(candidate => candidate.name === unit.name)?.name;
    return name ? `- ${name}: ${unit.verify ? 'verify and build image' : 'build image only'}` : '- Unknown Java module';
  }) ?? [];
  return [
    '## Customer Portal CI', '',
    `PR head: ${sha('PR_HEAD')} · base: ${sha('CI_BASE')} · tested commit: ${sha('GITHUB_SHA')}`, '',
    '| Check | Planned | Result |', '| --- | --- | --- |', ...rows, '',
    ...modules, ...(modules.length ? [''] : []),
    'This run does not establish cross-service E2E, staging, or deployment.', '',
  ].join('\n');
}

export function checkGate(plan, results) {
  if (results.plan !== 'success') throw new Error('Change planning did not succeed.');
  const expected = expectedJobs(plan);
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
    const plan = results.plan === 'success' ? JSON.parse(process.env.CI_PLAN) : null;
    if (process.env.GITHUB_STEP_SUMMARY) {
      appendFileSync(process.env.GITHUB_STEP_SUMMARY, gateSummary(plan, results));
    }
    if (!plan) throw new Error('Change planning did not succeed.');
    checkGate(plan, results);
    console.log('Selected jobs succeeded and unselected jobs were skipped.');
    return;
  }
  if (process.env.CI_COMPONENT) {
    publish(selectComponent(process.env.CI_COMPONENT));
    return;
  }
  const paths = changedPaths(process.env.CI_BASE);
  publish(paths === null ? select([], 'full') : select(paths));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
