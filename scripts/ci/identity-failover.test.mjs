import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import {
  choose,
  createStack,
  recovered,
  requireLocalEngine,
  runScenarios,
  services,
} from "../../verification/identity-failover-stack.mjs";

const localHost = "npipe:////./pipe/dockerDesktopLinuxEngine";

/** Docker with only the commands that a stack uses. It records every command with its environment. */
function fakeDocker({ resources = [], up = services, downFails = false } = {}) {
  const commands = [];
  let made = 0;
  const execute = (program, args, { env }) => {
    assert.equal(program, "docker");
    commands.push({ args, env });
    const text = args.join(" ");
    if (text.startsWith("context inspect")) return `${localHost}\n`;
    const project = /label=com\.docker\.compose\.project=(\S+)/.exec(text)?.[1];
    const own = resources.filter((entry) => entry.project === project);
    const ofKind = (kind) => own.filter((entry) => entry.kind === kind);
    if (args[0] === "ps" && args.includes("--format"))
      return ofKind("container")
        .map((c) => `${c.service} ${c.id}`)
        .join("\n");
    if (args[0] === "ps")
      return ofKind("container")
        .map((c) => c.id)
        .join("\n");
    if (args[1] === "ls")
      return ofKind(args[0])
        .map((entry) => entry.id)
        .join("\n");
    if (args[0] === "compose") {
      assert.deepEqual([args[1], args[3]], ["-p", "-f"]);
      const name = args[2];
      if (args[5] === "up") {
        const add = (kind, service) =>
          resources.push({
            kind,
            service,
            project: name,
            id: `id${(made += 1)}`,
          });
        add("network");
        add("volume");
        for (const service of up) add("container", service);
        if (up.length < services.length) throw new Error("up failed");
      } else if (args[5] === "down" && !downFails) {
        const kept = resources.filter((entry) => entry.project !== name);
        resources.splice(0, resources.length, ...kept);
      }
    }
    return "";
  };
  const changing = () =>
    commands
      .map(({ args }) => args)
      .filter(
        ([first, second]) =>
          first !== "ps" && first !== "context" && second !== "ls",
      );
  return { commands, changing, execute, resources };
}
const stackOn = (docker, options = {}) =>
  createStack({
    file: "f.yml",
    environment: {},
    execute: docker.execute,
    ...options,
  });
/** The stack of an earlier run with KEEP_STACK=1. */
const retained = () => [
  {
    kind: "container",
    service: "shard-a",
    project: "roomscanner-identity-failover-old",
    id: "old1",
  },
  { kind: "volume", project: "roomscanner-identity-failover-old", id: "old2" },
];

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
  assert.notEqual(stack.container("shard-a"), "old1");
  stack.close();
  assert.deepEqual(docker.resources, retained());
  for (const args of docker.changing())
    assert.ok(
      args[2] === "roomscanner-identity-failover-new" ||
        args[1].startsWith("id"),
      args.join(" "),
    );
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

test("a project that already exists is refused and not removed", () => {
  for (const entry of retained()) {
    const docker = fakeDocker({ resources: [entry] });
    const stack = stackOn(docker, { id: "old" });
    assert.throws(() => stack.start(), /already exists/);
    stack.close();
    assert.deepEqual(docker.resources, [entry]);
    assert.deepEqual(docker.changing(), []);
  }
});

test("a start that fails halfway removes only its own part", () => {
  const docker = fakeDocker({
    resources: retained(),
    up: ["directory", "redis"],
  });
  const stack = stackOn(docker, { id: "new" });
  assert.throws(() => stack.start(), /up failed/);
  assert.throws(
    () => stack.change("kill", "shard-a"),
    /this run has no shard-a/,
  );
  stack.close();
  assert.deepEqual(docker.resources, retained());
});

test("a cleanup that leaves something behind is reported", () => {
  const stack = stackOn(fakeDocker({ downFails: true }));
  stack.start();
  assert.throws(() => stack.close(), /was not removed completely/);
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
        () => stackOn(docker, { environment: { DOCKER_HOST: host } }),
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
  for (const { env } of docker.commands.slice(1))
    assert.deepEqual(env, {
      PATH: "p",
      DOCKER_CONFIG: "c",
      KEY: "k",
      DOCKER_HOST: localHost,
      COMPOSE_DISABLE_ENV_FILE: "1",
    });
});

test("only the names of scenarios are accepted", async () => {
  const scenarios = { first() {}, second() {} };
  assert.deepEqual(choose([], scenarios), ["first", "second"]);
  assert.deepEqual(choose(["second", "second"], scenarios), ["second"]);
  for (const name of ["toString", "constructor", "__proto__", "First", ""])
    assert.throws(() => choose([name], scenarios), /Unknown scenario/);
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

test("a healthy instance does not hide one that is still down", async () => {
  const wait = () => new Promise(setImmediate);
  let calls = 0;
  const up = async () => true;
  // Fails, answers once, fails again and then stays up.
  const late = async () => [false, true, false][calls++] ?? true;
  const times = await recovered(
    { "identity-1": up, "identity-2": late },
    1000,
    wait,
  );
  assert.deepEqual(Object.keys(times), ["identity-1", "identity-2"]);
  assert.equal(calls, 6);
  for (const down of [
    async () => false,
    () => Promise.reject(new Error("refused")),
  ])
    await assert.rejects(
      recovered(
        { gateway: up, "identity-1": up, "identity-2": down },
        20,
        wait,
      ),
      /identity-2 did not recover/,
    );
});
