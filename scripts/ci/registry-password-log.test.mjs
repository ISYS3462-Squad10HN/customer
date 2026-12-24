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

/** Runs the log check against a stand-in for Docker, and returns what it did to the stack. */
function checkLogs({ running = services, configured = services, project = 'roomscanner-customer-dev',
  disposable = '1', logs = '' } = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'registry-log-check-'));
  const environment = Object.fromEntries(configured.map(name => [name, { environment: { EUREKA_DEFAULT_ZONE: 'x' } }]));
  writeFileSync(join(dir, 'config.json'), JSON.stringify({ name: project, services: environment }));
  writeFileSync(join(dir, 'logs'), logs);
  writeFileSync(join(dir, 'docker'), `#!/usr/bin/env bash
case "$*" in
  *" config "*) cat "$FAKE/config.json" ;;
  *" ps --quiet "*) service=\${*: -1}; [[ " $RUNNING " == *" $service "* ]] && echo "id-$service" ;;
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
    env: { PATH: `${dir}:${process.env.PATH}`, FAKE: dir, RUNNING: running.join(' '), REGISTRY_PASSWORD: 'made-up',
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
  const { status, output, actions } = checkLogs({ running: services.filter(name => name !== 'event-service') });
  assert.equal(status, 1);
  assert.match(output, /event-service/);
  assert.deepEqual(actions, []);
});

test('the log check refuses when the settings and its list of services differ', () => {
  for (const configured of [services.slice(1), [...services, 'new-service']]) {
    const { status, actions } = checkLogs({ configured, running: configured, logs: everything });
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

test('the log check fails without printing the password when a service logs it', () => {
  const { status, output } = checkLogs({ logs: `${everything}at http://registry:made-up@service-registry\n` });
  assert.equal(status, 1);
  assert.match(output, /is in the log of/);
  assert.doesNotMatch(output, /made-up/);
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
