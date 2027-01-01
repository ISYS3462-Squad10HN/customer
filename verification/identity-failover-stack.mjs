// The disposable stack of identity-failover.mjs. Every run owns its own containers, network and volumes.
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';

const prefix = 'roomscanner-identity-failover-';
/** identity-failover.yml puts it on every container, network and volume. */
const runLabel = 'io.roomscanner.failover.run';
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
 * Docker is not asked anything before start(). Every resource gets the label of this run, which
 * nothing else can have. start() refuses names that are taken, and close() removes by that label.
 */
export function createStack({
  file,
  values = {},
  environment = process.env,
  execute = execFileSync,
  id = randomBytes(6).toString('hex'),
  pause = () =>
    Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 1000),
}) {
  const project = prefix + id;
  const run = randomBytes(16).toString('hex');
  const options = {
    encoding: 'utf8',
    maxBuffer: 2 ** 28,
    stdio: ['ignore', 'pipe', 'pipe'],
  };
  /** The environment of every command. The first command looks for the engine. */
  const connect = () => {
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
    return {
      ...Object.fromEntries(
        Object.entries(environment).filter(([name]) => !ambient.test(name)),
      ),
      ...values,
      FAILOVER_RUN: run,
      DOCKER_HOST: host,
      COMPOSE_DISABLE_ENV_FILE: '1',
    };
  };
  let env;
  const docker = (...args) => {
    env ??= connect();
    return execute('docker', args, { ...options, env }).trim();
  };
  const compose = (...args) =>
    docker('compose', '-p', project, '-f', file, ...args);
  const lines = (...args) =>
    docker(...args)
      .split('\n')
      .filter(Boolean);
  /** Names of the resources on this engine, all of them or only those with a label. */
  const names = (label) => {
    const filter = label ? ['--filter', `label=${label}`] : [];
    return {
      containers: lines('ps', '-a', ...filter, '--format', '{{.Names}}'),
      networks: lines('network', 'ls', ...filter, '--format', '{{.Name}}'),
      volumes: lines('volume', 'ls', ...filter, '--format', '{{.Name}}'),
    };
  };
  /** The names that Compose will use, as Compose itself resolves them. */
  const planned = () => {
    const config = JSON.parse(compose('config', '--format', 'json'));
    const resolved = (entries) => Object.values(entries).map((e) => e.name);
    return {
      containers: services.map((service) => `${project}-${service}-1`),
      networks: resolved(config.networks),
      volumes: resolved(config.volumes),
    };
  };
  const own = `${runLabel}=${run}`;
  /** Tries to remove everything this run made, and returns the names it found. */
  const removeOwn = () => {
    const made = names(own);
    for (const [command, found] of [
      [['rm', '-f', '-v'], made.containers],
      [['network', 'rm'], made.networks],
      [['volume', 'rm'], made.volumes],
    ])
      try {
        if (found.length) docker(...command, ...found);
      } catch {
        // close() tries again, and reports what stays.
      }
    return Object.values(made).flat();
  };

  let created = false;
  let complete = false;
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
      const plan = planned();
      const existing = names();
      const labelled = names(`com.docker.compose.project=${project}`);
      const taken = Object.keys(plan).flatMap((kind) => [
        ...labelled[kind],
        ...existing[kind].filter((name) => plan[kind].includes(name)),
      ]);
      assert.deepEqual(
        [...new Set(taken)],
        [],
        `${project} already exists. Nothing was changed`,
      );
      created = true;
      // Nothing runs, and so nothing is written, before every part is known to be new.
      compose('create');
      complete = true;
      const made = names(own);
      for (const kind of Object.keys(plan))
        assert.deepEqual(
          made[kind].sort(),
          plan[kind].sort(),
          `not all ${kind} were made by this run`,
        );
      const format = '{{.Label "com.docker.compose.service"}} {{.ID}}';
      containers = new Map(
        lines(
          'ps',
          '-a',
          '--no-trunc',
          '--filter',
          `label=${own}`,
          '--format',
          format,
        ).map((line) => line.split(' ')),
      );
      compose('up', '-d', '--no-recreate');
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
      // Docker goes on with a creation that was broken off. Its containers were seen up to 5 seconds
      // later, so then nothing may be found for 10 seconds.
      const needed = complete ? 1 : 11;
      let left = removeOwn();
      let empty = left.length ? 0 : 1;
      for (let again = 0; empty < needed && again < 60; again += 1) {
        pause();
        left = removeOwn();
        empty = left.length ? 0 : empty + 1;
      }
      assert.deepEqual(left, [], `${project} was not removed completely`);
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
 * Measures a recovery. Every call checks the exact time that has passed, so a good answer after the
 * limit is a failure too. Only the returned number is rounded.
 */
function stopwatch(what, limit, now) {
  const start = now();
  return () => {
    const passed = now() - start;
    assert.ok(passed <= limit, `${what} within ${limit} ms`);
    return Math.round(passed);
  };
}
const clock = {
  now: () => performance.now(),
  wait: (ms) => sleep(ms),
};

/**
 * Waits until every probe has succeeded three times in a row, and returns the time each one needed.
 * One healthy instance therefore cannot hide another one that is still down.
 */
export async function recovered(probes, limit, { now, wait } = clock) {
  const times = Object.entries(probes).map(async ([name, probe]) => {
    const elapsed = stopwatch(`${name} did not recover`, limit, now);
    for (let inARow = 0; ; await wait(100)) {
      inARow = (await probe().catch(() => false)) ? inARow + 1 : 0;
      const ms = elapsed();
      if (inARow === 3) return [name, ms];
    }
  });
  return Object.fromEntries(await Promise.all(times));
}

/**
 * Signs in through the gateway until this instance has answered one of the sign-ins, and returns
 * how long that took. `served` counts the sign-ins that the instance has answered so far.
 */
export async function servesAgain(
  instance,
  served,
  signIn,
  limit,
  { now, wait } = clock,
) {
  const elapsed = stopwatch(`the gateway did not use ${instance}`, limit, now);
  const before = served();
  while (served() === before) {
    elapsed();
    await signIn();
    await wait(200);
  }
  return elapsed();
}
