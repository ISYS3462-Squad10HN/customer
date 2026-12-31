import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const infra = new URL('../../infra/', import.meta.url);
const read = name => readFileSync(new URL(name, infra), 'utf8');

test('services that hold the registry password hide logins in their logs', () => {
  const blocks = read('compose.dev.yml').split(/^(?=\S)/m).filter(block => block.includes('EUREKA_DEFAULT_ZONE:'));
  assert.equal(blocks.length, 1, 'the registry address belongs in the shared discovery settings only');
  assert.match(blocks[0], /^x-discovery-environment:/);
  // Stage 1 intentionally preserves the old Compose format and every #390 log protection.
  assert.match(blocks[0], /^ {2}EUREKA_DEFAULT_ZONE: "http:\/\/registry:\$\{REGISTRY_PASSWORD:\?[^}]+\}@service-registry:8761\/eureka\/"$/m);
  assert.doesNotMatch(blocks[0], /^ {2}EUREKA_AUTH_PASSWORD:/m);

  const pattern = blocks[0].match(/^ {2}LOGGING_PATTERN_CONSOLE: "%replace\((.*)\)\{'(.*)', '(.*)'\}"$/m);
  assert.ok(pattern, 'the console pattern must replace logins');
  const [, line, login, hidden] = pattern;
  assert.match(line, /%m%n%wEx$/, 'the message and the stack trace must both be covered');
  assert.equal('at http://registry:made-up@service-registry:8761/eureka/'.replace(new RegExp(login), hidden),
    'at http://***@service-registry:8761/eureka/');
});

test('no other Compose file replaces the log pattern', () => {
  const others = readdirSync(infra).filter(name => /^compose\..*\.yml$/.test(name) && name !== 'compose.dev.yml');
  for (const name of others) assert.doesNotMatch(read(name), /LOGGING_PATTERN/, name);
});

const services = ['api-gateway', 'commerce-service', 'discovery-service', 'event-service', 'identity-service',
  'notification-service', 'review-service'];

const containers = services.flatMap(name => (name === 'commerce-service' ? [`${name}-1`, `${name}-2`] : [`${name}-1`]));

/** Runs the log check against a stand-in for Docker, and returns what it did to the stack. */
function checkLogs({ running = containers, configured = services, project = 'roomscanner-customer-dev',
  disposable = '1', logs = '', leaking = '', unreadable = '' } = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'registry-log-check-'));
  const environment = Object.fromEntries(configured.map(name => [name, { environment: { EUREKA_DEFAULT_ZONE: 'x' } }]));
  writeFileSync(join(dir, 'config.json'), JSON.stringify({ name: project, services: environment }));
  writeFileSync(join(dir, 'logs'), logs);
  writeFileSync(join(dir, 'docker'), `#!/usr/bin/env bash
case "$*" in
  *" config "*) cat "$FAKE/config.json" ;;
  *" ps --quiet "*) for id in $RUNNING; do [[ "$id" == "\${*: -1}"-[0-9] ]] && echo "$id"; done ;;
  "logs $UNREADABLE") echo 'made-up: cannot read the log' >&2; exit 1 ;;
  "logs $LEAKING") cat "$FAKE/logs"; echo 'at http://registry:made-up@service-registry' ;;
  logs*) cat "$FAKE/logs" ;;
  *" stop "*) echo stop >> "$FAKE/actions" ;;
  *" up "*) echo "up $REGISTRY_PASSWORD" >> "$FAKE/actions" ;;
esac
exit 0
`, { mode: 0o755 });
  writeFileSync(join(dir, 'sleep'), '#!/bin/sh\n', { mode: 0o755 });
  writeFileSync(join(dir, 'actions'), '');
  const result = spawnSync('bash', [fileURLToPath(new URL('registry-log-check.sh', infra)), '-f', 'compose.yml'], {
    encoding: 'utf8',
    env: { PATH: `${dir}:${process.env.PATH}`, FAKE: dir, RUNNING: running.join(' '), LEAKING: leaking,
      UNREADABLE: unreadable, REGISTRY_PASSWORD: 'made-up',
      ROOMSCANNER_DISPOSABLE_STACK: disposable },
  });
  const actions = readFileSync(join(dir, 'actions'), 'utf8').trim().split('\n').filter(Boolean);
  rmSync(dir, { recursive: true });
  return { status: result.status, output: result.stdout + result.stderr, actions };
}

const everything = 'I/O error on GET request\nstatus code 401\nregistration status: 204\n';

test('the log check passes when every service reports the problem without the password', () => {
  const { status, output, actions } = checkLogs({ logs: everything });
  assert.equal(status, 0, output);
  for (const name of services) assert.ok(output.includes(name), name);
  assert.deepEqual(actions, ['stop', 'up not-made-up', 'up made-up']);
});

test('the log check names a missing service before it touches the registry', () => {
  const { status, output, actions } = checkLogs({ running: containers.filter(id => id !== 'event-service-1') });
  assert.equal(status, 1);
  assert.match(output, /event-service/);
  assert.deepEqual(actions, []);
});

test('the log check refuses when the settings and its list of services differ', () => {
  for (const configured of [services.slice(1), [...services, 'new-service']]) {
    const { status, actions } = checkLogs({ configured, running: [...containers, 'new-service-1'], logs: everything });
    assert.equal(status, 1);
    assert.deepEqual(actions, []);
  }
});

test('the log check only runs on a stack that is marked as disposable', () => {
  for (const stack of [{ disposable: '' }, { project: 'roomscanner-customer-deploy' }]) {
    const { status, output, actions } = checkLogs({ ...stack, logs: everything });
    assert.equal(status, 1);
    assert.match(output, /disposable/);
    assert.deepEqual(actions, []);
  }
});

test('the log check restores the registry when a check fails', () => {
  const { status, actions } = checkLogs({ logs: 'nothing useful' });
  assert.equal(status, 1);
  assert.deepEqual(actions, ['stop', 'up made-up']);
});

test('the log check needs both Commerce replicas before it touches the registry', () => {
  for (const missing of ['commerce-service-1', 'commerce-service-2']) {
    const { status, output, actions } = checkLogs({ running: containers.filter(id => id !== missing), logs: everything });
    assert.equal(status, 1);
    assert.match(output, /commerce-service \(1 of 2\)/);
    assert.deepEqual(actions, []);
  }
});

test('the log check fails without printing the password when any container logs it', () => {
  for (const leaking of containers) {
    const { status, output } = checkLogs({ logs: everything, leaking });
    assert.equal(status, 1, leaking);
    assert.match(output, new RegExp(`is in the log of: ${leaking.slice(0, -2)}\n`));
    assert.doesNotMatch(output, /made-up/);
  }
});

test('the log check fails when it cannot read a log at the end', () => {
  for (const unreadable of containers) {
    const { status, output } = checkLogs({ logs: everything, unreadable });
    assert.equal(status, 1, unreadable);
    assert.match(output, new RegExp(`Could not read the log of ${unreadable.slice(0, -2)}\n`));
    assert.doesNotMatch(output, /made-up/);
  }
});

test('stack logs lose every credential before they are uploaded', () => {
  const marker = 'marker-0123456789';
  const { status, stdout } = spawnSync(process.execPath, [fileURLToPath(new URL('hide-secrets.mjs', import.meta.url))], {
    encoding: 'utf8', input: `a http://registry:${marker}@host/\nb Basic ${Buffer.from(`registry:${marker}`).toString('base64')}\nc ${marker}\nd http://x:other@host/ ok\n`,
    env: { REGISTRY_PASSWORD: marker, EMPTY_PASSWORD: '' },
  });
  assert.equal(status, 0);
  assert.equal(stdout, 'a http://***@host/\nb Basic ***\nc ***\nd http://***@host/ ok\n');

  const workflow = readFileSync(new URL('../../.github/workflows/pr-validation.yml', import.meta.url), 'utf8');
  for (const line of workflow.split('\n').filter(text => / logs /.test(text) && text.includes('docker compose'))) {
    assert.match(line, /\| node scripts\/ci\/hide-secrets\.mjs > compose\.log$/);
  }
});
