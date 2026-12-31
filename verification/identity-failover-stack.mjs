// The disposable stack of identity-failover.mjs. Every run owns its own containers, network and volumes.
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const prefix = 'roomscanner-identity-failover-';
export const services = [
  'directory',
  'shard-a',
  'shard-b',
  'redis',
  'service-registry',
  'identity-1',
  'identity-2',
  'api-gateway',
];
export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** A socket or pipe of this computer. Everything else can be another machine, also a loopback port. */
export function requireLocalEngine(host) {
  assert.match(
    host,
    /^(unix:\/\/\/|npipe:\/\/\/\/\.\/pipe\/)/,
    'Docker must run on this computer, through its own socket or pipe',
  );
  return host;
}

/**
 * Nothing exists until start(). It refuses a project that already has resources, and close() only
 * touches the project that start() made.
 */
export function createStack({
  file,
  values = {},
  environment = process.env,
  execute = execFileSync,
  id = randomBytes(6).toString('hex'),
}) {
  const project = prefix + id;
  const options = {
    encoding: 'utf8',
    maxBuffer: 2 ** 28,
    stdio: ['ignore', 'pipe', 'pipe'],
  };
  const host = requireLocalEngine(
    environment.DOCKER_HOST ||
      execute(
        'docker',
        ['context', 'inspect', '--format', '{{.Endpoints.docker.Host}}'],
        { ...options, env: environment },
      ).trim(),
  );
  // Another project name, file or engine in the shell must not redirect a command.
  const ambient = /^(COMPOSE_|DOCKER_(?!CONFIG$))/i;
  const env = {
    ...Object.fromEntries(
      Object.entries(environment).filter(([name]) => !ambient.test(name)),
    ),
    ...values,
    DOCKER_HOST: host,
    COMPOSE_DISABLE_ENV_FILE: '1',
  };
  const docker = (...args) =>
    execute('docker', args, { ...options, env }).trim();
  const compose = (...args) =>
    docker('compose', '-p', project, '-f', file, ...args);
  const mine = ['--filter', `label=com.docker.compose.project=${project}`];
  const resources = () =>
    [
      docker('ps', '-aq', ...mine),
      docker('network', 'ls', '-q', ...mine),
      docker('volume', 'ls', '-q', ...mine),
    ].flatMap((list) => list.split('\n').filter(Boolean));

  let created = false;
  let containers = new Map();
  /** The container that this run made. Its ID never belongs to another container. */
  const container = (service) => {
    assert.ok(containers.has(service), `this run has no ${service}`);
    return containers.get(service);
  };

  return {
    project,
    docker,
    container,
    start() {
      assert.deepEqual(
        resources(),
        [],
        `${project} already exists. Nothing was changed`,
      );
      created = true;
      compose('up', '-d');
      const format = '{{.Label "com.docker.compose.service"}} {{.ID}}';
      const found = docker(
        'ps',
        '-a',
        '--no-trunc',
        ...mine,
        '--format',
        format,
      )
        .split('\n')
        .map((line) => line.split(' '));
      assert.deepEqual(
        found.map(([service]) => service).sort(),
        [...services].sort(),
        'every service must have exactly one container',
      );
      containers = new Map(found);
    },
    /** Everything a service has logged. PostgreSQL logs to stderr. */
    logs(service) {
      const args = ['logs', container(service)];
      const { status, stdout, stderr } = spawnSync('docker', args, {
        ...options,
        env,
      });
      assert.equal(status, 0, `no logs of ${service}`);
      return stdout + stderr;
    },
    /** Pauses, kills or starts one part. */
    change(action, service) {
      assert.ok(['pause', 'unpause', 'kill', 'start'].includes(action), action);
      docker(action, container(service));
    },
    /** Removes what this run made, or keeps it and tells how to remove it later. */
    close(keep = false) {
      if (!created) return;
      created = false;
      if (keep) {
        console.log(
          `Kept. Remove it with: docker compose -p ${project} down -v`,
        );
        return;
      }
      compose('down', '-v');
      assert.deepEqual(
        resources(),
        [],
        `${project} was not removed completely`,
      );
    },
  };
}

/** The scenarios to run. A misspelled name is an error, not a run without any scenario. */
export function choose(names, scenarios) {
  const known = Object.keys(scenarios);
  const unknown = names.filter((name) => !known.includes(name));
  assert.deepEqual(
    unknown,
    [],
    `Unknown scenario. Choose from ${known.join(', ')}`,
  );
  return names.length ? [...new Set(names)] : known;
}

/** Runs the scenarios until one fails, and tells whether all of them ran and passed. */
export async function runScenarios(chosen, scenarios, customers) {
  let passed = 0;
  for (const name of chosen) {
    console.log(name);
    try {
      await scenarios[name](...customers);
      passed += 1;
    } catch (error) {
      console.error(`  FAILED: ${error.message}`);
      break;
    }
  }
  return passed > 0 && passed === chosen.length;
}

/**
 * Waits until every probe has succeeded three times in a row, and returns the time each one needed.
 * One healthy instance therefore cannot hide another one that is still down.
 */
export async function recovered(probes, limit, wait = () => sleep(100)) {
  const start = performance.now();
  const times = Object.entries(probes).map(async ([name, probe]) => {
    for (let inARow = 0; ; await wait()) {
      inARow = (await probe().catch(() => false)) ? inARow + 1 : 0;
      const ms = Math.round(performance.now() - start);
      if (inARow === 3) return [name, ms];
      assert.ok(ms < limit, `${name} did not recover within ${limit} ms`);
    }
  });
  return Object.fromEntries(await Promise.all(times));
}
