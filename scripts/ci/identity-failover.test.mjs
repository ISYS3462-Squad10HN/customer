import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { readFileSync } from "node:fs";
import test from "node:test";
import { fileURLToPath } from "node:url";
import {
  choose,
  createStack,
  recovered,
  requireLocalEngine,
  runScenarios,
  servesAgain,
  services,
} from "../../verification/identity-failover-stack.mjs";

const localHost = "npipe:////./pipe/dockerDesktopLinuxEngine";

/** What a project needs, with the names that Compose gives it. */
const parts = (project) => [
  { kind: "network", name: `${project}_default` },
  { kind: "volume", name: `${project}_shard-a-data` },
  ...services.map((service) => ({
    kind: "container",
    name: `${project}-${service}-1`,
    service,
  })),
];

/**
 * Docker with only the commands that a stack uses. It records every command with its environment.
 * Like the real one, it uses an existing volume of the same name. `beforeCreate` changes the
 * resources between the check and the creation. `refusals` is how often a volume is still in use.
 */
function fakeDocker({
  resources = [],
  failAt = Infinity,
  refusals = 0,
  beforeCreate = () => {},
} = {}) {
  const commands = [];
  const started = [];
  let made = 0;
  const compose = ([, , project, , , command], env) => {
    const planned = parts(project);
    if (command === "config") {
      const named = (kind) =>
        Object.fromEntries(
          planned
            .filter((entry) => entry.kind === kind)
            .map(({ name }) => [name, { name }]),
        );
      return JSON.stringify({
        networks: named("network"),
        volumes: named("volume"),
      });
    }
    if (command === "create") {
      beforeCreate(resources, project);
      for (const [index, part] of planned.entries()) {
        if (index === failAt) throw new Error("create failed");
        const same = resources.find(
          ({ kind, name }) => kind === part.kind && name === part.name,
        );
        if (same && part.kind !== "volume") throw new Error("name in use");
        const labels = { project, run: env.FAILOVER_RUN };
        if (!same)
          resources.push({ ...part, ...labels, id: `id${(made += 1)}` });
      }
    }
    if (command === "up") started.push(project);
    return "";
  };
  const execute = (program, args, { env }) => {
    assert.equal(program, "docker");
    commands.push({ args, env });
    if (args[0] === "context") return `${localHost}\n`;
    if (args[0] === "compose") return compose(args, env);
    const kind = ["network", "volume"].includes(args[0])
      ? args[0]
      : "container";
    if (args[0] === "ps" || args[1] === "ls") {
      const [, label, value] = /label=(\S+)=(\S+)/.exec(args.join(" ")) ?? [];
      const key = { "io.roomscanner.failover.run": "run" }[label] ?? "project";
      const found = resources.filter(
        (entry) => entry.kind === kind && (!label || entry[key] === value),
      );
      const withIds = args.at(-1).includes(".ID");
      return found
        .map((entry) => (withIds ? `${entry.service} ${entry.id}` : entry.name))
        .join("\n");
    }
    if (args.includes("rm") && kind === "volume" && refusals-- > 0)
      throw new Error("volume is in use");
    if (args.includes("rm"))
      for (const name of args.slice(args.indexOf("rm") + 1)) {
        const index = resources.findIndex(
          (entry) => entry.kind === kind && entry.name === name,
        );
        if (index >= 0) resources.splice(index, 1);
      }
    return "";
  };
  const reading = ["ps", "context", "ls", "config"];
  const changing = () =>
    commands
      .map(({ args }) => args)
      .filter((args) => !args.some((arg) => reading.includes(arg)));
  return { commands, changing, execute, resources, started };
}
const stackOn = (docker, options = {}) =>
  createStack({
    file: "f.yml",
    environment: {},
    execute: docker.execute,
    pause: () => {},
    ...options,
  });
const projectOf = (id) => `roomscanner-identity-failover-${id}`;
/** The stack of an earlier run with KEEP_STACK=1. */
const retained = () =>
  parts(projectOf("old")).map((part, index) => ({
    ...part,
    project: projectOf("old"),
    run: "earlier",
    id: `old${index}`,
  }));

test("two runs never share a project, and the file fixes no name or host port", () => {
  const docker = fakeDocker();
  assert.notEqual(stackOn(docker).project, stackOn(docker).project);
  const file = readFileSync(
    new URL("../../verification/identity-failover.yml", import.meta.url),
    "utf8",
  );
  assert.doesNotMatch(file, /^\s*(name|container_name|external):/m);
  const ports = [...file.matchAll(/ports: (.*)/g)].map((match) => match[1]);
  assert.deepEqual(ports, ["['127.0.0.1::8081']", "['127.0.0.1::8080']"]);
});

test("a run leaves a retained stack alone, from the start to the cleanup", () => {
  const docker = fakeDocker({ resources: retained() });
  const stack = stackOn(docker, { id: "new" });
  stack.start();
  stack.change("kill", "shard-a");
  assert.match(stack.container("shard-a"), /^id/);
  stack.close();
  assert.deepEqual(docker.resources, retained());
  assert.deepEqual(docker.started, [projectOf("new")]);
  for (const args of docker.changing())
    assert.doesNotMatch(args.join(" "), /failover-old|old\d/);
});

test("a kept stack stays, and a refused one is never offered for removal", (t) => {
  const log = t.mock.method(console, "log", () => {});
  const docker = fakeDocker();
  const stack = stackOn(docker, { id: "new" });
  stack.start();
  const made = [...docker.resources];
  stack.close(true);
  assert.deepEqual(docker.resources, made);
  assert.match(
    log.mock.calls[0].arguments[0],
    /-p roomscanner-identity-failover-new down -v$/,
  );
  const refused = stackOn(docker, { id: "new" });
  assert.throws(() => refused.start(), /already exists/);
  refused.close(true);
  assert.equal(log.mock.callCount(), 1);
  assert.deepEqual(docker.resources, made);
});

test("a name that is taken is refused, with or without the labels of Compose", () => {
  for (const kept of retained())
    for (const entry of [
      kept,
      { ...kept, project: undefined, run: undefined },
      { ...kept, project: "another-project", run: undefined },
      { ...kept, name: "another-name" },
    ]) {
      const docker = fakeDocker({ resources: [entry] });
      const stack = stackOn(docker, { id: "old" });
      assert.throws(() => stack.start(), /already exists/);
      stack.close();
      assert.deepEqual(docker.resources, [entry]);
      assert.deepEqual(docker.changing(), []);
    }
});

test("a resource that appears after the check is neither used nor removed", () => {
  for (const { kind, name } of parts(projectOf("new"))) {
    const foreign = { kind, name, id: "foreign" };
    const docker = fakeDocker({ beforeCreate: (all) => all.push(foreign) });
    const stack = stackOn(docker, { id: "new" });
    assert.throws(() => stack.start(), /made by this run|name in use/);
    stack.close();
    assert.deepEqual(docker.started, []);
    assert.deepEqual(docker.resources, [foreign]);
  }
});

test("the cleanup leaves a resource of the same project that this run did not make", () => {
  const docker = fakeDocker();
  const stack = stackOn(docker, { id: "new" });
  stack.start();
  const added = {
    kind: "volume",
    name: `${projectOf("new")}_later`,
    project: projectOf("new"),
    id: "later",
  };
  docker.resources.push(added);
  stack.close();
  assert.deepEqual(docker.resources, [added]);
});

test("a start that fails halfway removes only its own part", () => {
  const docker = fakeDocker({ resources: retained(), failAt: 4 });
  const stack = stackOn(docker, { id: "new" });
  assert.throws(() => stack.start(), /create failed/);
  assert.throws(
    () => stack.change("kill", "shard-a"),
    /this run has no shard-a/,
  );
  assert.ok(docker.resources.length > retained().length);
  stack.close();
  assert.deepEqual(docker.resources, retained());
});

test("a container that Docker finishes after a failed start is removed too", () => {
  const docker = fakeDocker({ failAt: 4 });
  let pauses = 0;
  const pause = () => {
    pauses += 1;
    if (pauses !== 5) return;
    const run = docker.commands.at(-1).env.FAILOVER_RUN;
    docker.resources.push({ kind: "container", name: "late", run });
  };
  const stack = stackOn(docker, { pause });
  assert.throws(() => stack.start(), /create failed/);
  stack.close();
  assert.deepEqual(docker.resources, []);
  // Found after 5 pauses. Then nothing for 11 checks in a row.
  assert.equal(pauses, 16);
});

test("the cleanup tries again, and reports what stays", () => {
  const docker = fakeDocker({ refusals: 2 });
  const stack = stackOn(docker);
  stack.start();
  stack.close();
  assert.deepEqual(docker.resources, []);
  const stuck = stackOn(fakeDocker({ refusals: Infinity }));
  stuck.start();
  assert.throws(() => stuck.close(), /was not removed completely/);
});

test("only a Docker engine on this computer is used", () => {
  for (const host of ["unix:///var/run/docker.sock", localHost])
    assert.equal(requireLocalEngine(host), host);
  for (const host of [
    "ssh://admin@testing.example",
    "tcp://127.0.0.1:2375",
    "npipe:////server/pipe/docker_engine",
    "",
  ]) {
    assert.throws(() => requireLocalEngine(host), /on this computer/);
    const docker = fakeDocker();
    if (host) {
      assert.throws(
        () => stackOn(docker, { environment: { DOCKER_HOST: host } }).start(),
        /on this computer/,
      );
      assert.deepEqual(docker.commands, []);
    }
  }
});

test("Docker and Compose settings of the shell do not reach a command", () => {
  const docker = fakeDocker();
  const environment = {
    PATH: "p",
    DOCKER_CONFIG: "c",
    DOCKER_CONTEXT: "testing",
    COMPOSE_PROJECT_NAME: "other",
    COMPOSE_FILE: "other.yml",
    compose_profiles: "other",
  };
  const stack = stackOn(docker, { environment, values: { KEY: "k" } });
  stack.start();
  stack.close();
  for (const { env } of docker.commands.slice(1)) {
    const { FAILOVER_RUN, ...rest } = env;
    assert.match(FAILOVER_RUN, /^[0-9a-f]{32}$/);
    assert.deepEqual(rest, {
      PATH: "p",
      DOCKER_CONFIG: "c",
      KEY: "k",
      DOCKER_HOST: localHost,
      COMPOSE_DISABLE_ENV_FILE: "1",
    });
  }
});

test("only the names of scenarios are accepted", async () => {
  const scenarios = { first() {}, second() {} };
  assert.deepEqual(choose([], scenarios), ["first", "second"]);
  assert.deepEqual(choose(["second", "second"], scenarios), ["second"]);
  for (const name of ["toString", "constructor", "__proto__", "First", ""])
    assert.throws(() => choose([name], scenarios), /Unknown scenario/);
});

test("a wrong name stops the script before it looks for Docker", () => {
  const script = new URL(
    "../../verification/identity-failover.mjs",
    import.meta.url,
  );
  // This engine would be refused too, so the message shows which check comes first.
  const { status, stderr } = spawnSync(
    process.execPath,
    [fileURLToPath(script), "nope"],
    {
      encoding: "utf8",
      env: { DOCKER_HOST: "ssh://nobody@docker.example" },
    },
  );
  assert.equal(status, 1);
  assert.match(stderr, /Unknown scenario/);
  assert.doesNotMatch(stderr, /on this computer/);
});

test("a run passes only when every chosen scenario ran and passed", async (t) => {
  t.mock.method(console, "log", () => {});
  t.mock.method(console, "error", () => {});
  const ran = [];
  const scenarios = {
    good: async (customer) => ran.push(customer),
    bad: async () => assert.fail("no"),
  };
  assert.equal(await runScenarios(["good"], scenarios, ["a"]), true);
  assert.equal(await runScenarios(["bad", "good"], scenarios, ["b"]), false);
  assert.equal(await runScenarios([], scenarios, []), false);
  assert.deepEqual(ran, ["a"]);
});

/** Time that passes only when a test says so, also by a fraction of a millisecond. */
function fakeClock() {
  let time = 1000.25;
  const pass = (ms) => (time += ms);
  return { pass, now: () => time, wait: async (ms) => void pass(ms) };
}

test("a healthy instance does not hide one that is still down", async () => {
  let calls = 0;
  const up = async () => true;
  // Fails, answers once, fails again and then stays up.
  const late = async () => [false, true, false][calls++] ?? true;
  const probes = { "identity-1": up, "identity-2": late };
  const times = await recovered(probes, 10_000, fakeClock());
  assert.deepEqual(Object.keys(times), ["identity-1", "identity-2"]);
  assert.equal(calls, 6);
  for (const down of [
    async () => false,
    () => Promise.reject(new Error("refused")),
  ])
    await assert.rejects(
      recovered(
        { gateway: up, "identity-1": up, "identity-2": down },
        10_000,
        fakeClock(),
      ),
      /identity-2 did not recover within 10000 ms/,
    );
});

test("a recovery counts up to its limit, and not a fraction later", async () => {
  // Two waits of 100 ms, and a third answer that takes this long.
  const recovery = (last) => {
    const clock = fakeClock();
    let calls = 0;
    const probe = async () => {
      calls += 1;
      if (calls === 3) clock.pass(last);
      return true;
    };
    return recovered({ gateway: probe }, 500, clock);
  };
  assert.deepEqual(await recovery(300), { gateway: 500 });
  await assert.rejects(recovery(300.25), /gateway did not recover within 500/);
  await assert.rejects(recovery(5000), /gateway did not recover within 500/);
});

test("a returned instance must serve before its limit, and not a fraction later", async () => {
  // The instance answers the second sign-in, which takes this long. Each sign-in is followed by a
  // wait of 200 ms.
  const back = (last) => {
    const clock = fakeClock();
    let signIns = 0;
    const signIn = async () => {
      signIns += 1;
      if (signIns === 2) clock.pass(last);
    };
    const served = () => (signIns < 2 ? 7 : 8);
    return servesAgain("identity-1", served, signIn, 500, clock);
  };
  assert.equal(await back(100), 500);
  await assert.rejects(back(100.25), /did not use identity-1 within 500 ms/);
  await assert.rejects(back(5000), /did not use identity-1 within 500 ms/);
  const refused = async () => assert.fail("a sign-in failed");
  await assert.rejects(
    servesAgain("identity-1", () => 7, refused, 500, fakeClock()),
    /a sign-in failed/,
  );
  await assert.rejects(
    servesAgain(
      "identity-1",
      () => 7,
      async () => {},
      500,
      fakeClock(),
    ),
    /did not use identity-1 within 500 ms/,
  );
});
