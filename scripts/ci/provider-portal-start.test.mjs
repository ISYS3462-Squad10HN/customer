import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';

const script = readFileSync(new URL('../../infra/data/provider-portal.sh', import.meta.url), 'utf8');
const ready = 'The Provider Portal login is ready.';
const booking = [
  'rs.cp.pp.booking-quote.request',
  'rs.cp.pp.booking-create.request',
  'rs.cp.pp.booking-status.request',
  'rs.cp.pp.booking-cancel.request',
  'rs.cp.pp.payment-settlement',
];
const property = ['rs.cp.pp.room-search.request', 'rs.cp.pp.provider-rooms.request'];
const readTopics = [...booking, ...property, 'rs.cp.pp.rating-statistics.reply', 'rs.cp.pp.public-reviews.reply'];
const writeTopics = [
  ...[...booking, ...property].map((topic) => `${topic}.dlq`),
  ...[...booking.slice(0, 4), ...property].map((topic) => topic.replace('rs.cp.pp.', 'rs.pp.cp.').replace('.request', '.reply')),
  'rs.pp.cp.booking-outcome', 'rs.pp.cp.rating-statistics.request', 'rs.pp.cp.public-reviews.request',
];
const aclLines = (type, name, pattern, operation) =>
  `Current ACLs for resource \`ResourcePattern(resourceType=${type}, name=${name}, patternType=${pattern})\`:\n` +
  [operation, 'DESCRIBE'].map((op) => ` (principal=User:provider-portal, host=*, operation=${op}, permissionType=ALLOW)\n`).join('');
const completeAcl = [
  ...readTopics.map((topic) => aclLines('TOPIC', topic, 'LITERAL', 'READ')),
  ...writeTopics.map((topic) => aclLines('TOPIC', topic, 'LITERAL', 'WRITE')),
  aclLines('GROUP', 'pp-', 'PREFIXED', 'READ'),
].join('\n');
const completeCredential = "SCRAM credential configs for user-principal 'provider-portal' are SCRAM-SHA-512=iterations=8192\n";


// A broker with one partition per topic, whose newest offset is 7. "offsets" holds "group topic committed" lines.
// Like the real tool, consumer-groups prints its errors and still exits with 0.
const broker = `kafka-tool() {
  local tool=$1 call="$*" group='' topics=() next=''
  shift
  echo "$call" >> calls
  for word in "$@"; do
    case "$next" in --group) group=$word ;; --topic) topics+=("\${word%%:*}") ;; esac
    case "$word" in --topic=*) word=\${word#--topic=}; topics+=("\${word%%:*}"); next='' ;; *) next=$word ;; esac
  done
  if [[ -n "\${FAIL:-}" && "$call" == $FAIL ]]; then echo 'Error: the broker refused' >&2; return 0; fi
  case "$call" in
    topics*--create*) echo "\${topics[0]}" >> topics ;;
    topics*--list*) cat topics ;;
    topics*--describe*)
      count=1
      if [[ "\${PARTIAL_OFFSETS:-}" == "\${topics[0]}" ]]; then count=2; fi
      echo "Topic: \${topics[0]} PartitionCount: $count ReplicationFactor: 1"
      for ((i=0; i<count; i++)); do echo "Topic: \${topics[0]} Partition: $i Leader: 1 Replicas: 1 Isr: 1"; done ;;
    acls*--list*) cat access ;;
    configs*--describe*) cat credential ;;
    get-offsets*) sort -u topics | grep -Ex -- "\${topics[0]}" | sed "s/$/:0:\${INVALID_OFFSET:-7}/" ;;
    *--list*--state*)
      echo 'GROUP STATE'
      cut -d' ' -f1 offsets | sort -u | while read -r name; do echo "$name \${STATE:-Empty}"; done ;;
    *--describe*--offsets*)
      echo 'GROUP TOPIC PARTITION CURRENT-OFFSET LOG-END-OFFSET LAG'
      while read -r name topic at; do
        if [[ "$name" == "$group" ]]; then echo "$name $topic 0 $at 7 $((7 - at)) - - -"; fi
      done < offsets ;;
    *--reset-offsets*)
      if [[ -n "\${IGNORE_RESET:-}" ]]; then return 0; fi
      for topic in "\${topics[@]}"; do
        grep -v "^$group $topic " offsets > kept || true
        { cat kept; echo "$group $topic \${ARRIVING:-7}"; } > offsets
      done ;;
  esac
}
`;

function start({ offsets = [], access = false, permissions = access ? completeAcl : '', credential = access ? completeCredential : '', env = {} } = {}) {
  const cwd = mkdtempSync(join(tmpdir(), 'provider-portal-'));
  try {
    writeFileSync(join(cwd, 'offsets'), offsets.map((line) => `${line}\n`).join(''));
    writeFileSync(join(cwd, 'access'), permissions);
    writeFileSync(join(cwd, 'credential'), credential);
    const testable = script.replace('"/opt/kafka/bin/kafka-$tool.sh"', 'kafka-tool "$tool"');
    assert.notEqual(testable, script);
    const run = spawnSync('bash', ['-s'], {
      cwd,
      input: broker + testable,
      encoding: 'utf8',
      env: {
        ...process.env,
        DATA_ADMIN_PASSWORD: 'synthetic',
        PROVIDER_PORTAL_KAFKA_PASSWORD: 'synthetic-password',
        ...env,
      },
    });
    const calls = existsSync(join(cwd, 'calls')) ? readFileSync(join(cwd, 'calls'), 'utf8').split('\n') : [];
    const committed = readFileSync(join(cwd, 'offsets'), 'utf8').split('\n').filter(Boolean).sort();
    return { ...run, calls, committed };
  } finally {
    rmSync(cwd, { recursive: true, force: true });
  }
}

const at = (offset, topics = { 'pp-booking': booking, 'pp-property': property }) =>
  Object.entries(topics).flatMap(([group, names]) => names.map((topic) => `${group} ${topic} ${offset}`));
const givesAccess = (call) =>
  /^acls.*--add.*User:provider-portal/.test(call) || /^configs.*--alter.*provider-portal/.test(call);

function refused(run, reason) {
  assert.notEqual(run.status, 0, run.stdout);
  assert.match(run.stderr, reason);
  assert.doesNotMatch(run.stdout, new RegExp(ready));
  assert.equal(run.calls.some(givesAccess), false, 'access was given');
}

test('a first start skips the old messages before it gives access', () => {
  const run = start();
  assert.equal(run.status, 0, run.stderr);
  assert.match(run.stdout, new RegExp(ready));
  assert.deepEqual(run.committed, at(7).sort());
  const lastReset = run.calls.findLastIndex((call) => call.includes('--reset-offsets'));
  const lastCheck = run.calls.findLastIndex((call) => call.includes('--describe --offsets'));
  assert.ok(lastReset >= 0 && lastCheck > lastReset);
  assert.ok(run.calls.findIndex(givesAccess) > lastCheck, 'access came before the last check');
});

test('PP can read only the requests whose starting point was settled', () => {
  const run = start();
  const reads = run.calls.filter((call) => /^acls.*--add.*User:provider-portal --operation Read/.test(call));
  const requests = [...reads.join(' ').matchAll(/--topic=(\S+)/g)]
    .map(([, topic]) => topic)
    .filter((topic) => !topic.endsWith('.reply'));
  assert.deepEqual(requests.sort(), [...booking, ...property].sort());
});

test('no access is given when a starting point was not saved', () => {
  refused(start({ env: { IGNORE_RESET: '1' } }), /pp-booking.*booking-quote/s);
});

test('no access is given when the broker omits a partition from a successful offset response', () => {
  const run = start({ env: { PARTIAL_OFFSETS: booking[0] } });
  refused(run, /Incomplete or invalid partition offsets/);
  assert.equal(run.calls.some((call) => call.includes('--reset-offsets')), false);
});

test('no access is given when the broker returns an invalid latest offset', () => {
  const run = start({ env: { INVALID_OFFSET: '-1' } });
  refused(run, /Incomplete or invalid partition offsets/);
  assert.equal(run.calls.some((call) => call.includes('--reset-offsets')), false);
});

test('no access is given while new requests still arrive', () => {
  refused(start({ env: { ARRIVING: '5' } }), /Stop/);
});

for (const [name, call] of [
  ['the list of groups', '*consumer-groups*--list*'],
  ['the reset', '*--reset-offsets*'],
  ['the check', '*--describe*--offsets*'],
])
  test(`no access is given when ${name} fails`, () => {
    refused(start({ env: { FAIL: call } }), /the broker refused/);
  });

for (const call of ['*consumer-groups*--list*', '*--describe*--offsets*'])
  test(`a failed question never moves saved positions (${call})`, () => {
    for (const decision of ['keep', 'skip']) {
      const run = start({ offsets: at(3), env: { FAIL: call, PROVIDER_PORTAL_BACKLOG: decision } });
      refused(run, /the broker refused/);
      assert.deepEqual(run.committed, at(3).sort());
      assert.equal(
        run.calls.some((made) => made.includes('--reset-offsets')),
        false,
      );
    }
  });

test('a group that already exists with waiting messages needs a decision', () => {
  const run = start({ offsets: at(3) });
  refused(run, /PROVIDER_PORTAL_BACKLOG/);
  assert.deepEqual(run.committed, at(3).sort());
});

test('a group that knows only some partitions needs a decision', () => {
  const offsets = at(7, { 'pp-booking': booking.slice(0, 2) });
  const run = start({ offsets });
  refused(run, /PROVIDER_PORTAL_BACKLOG/);
  assert.deepEqual(
    run.committed.filter((line) => line.startsWith('pp-booking')),
    offsets.sort(),
  );
});

test('skip moves an existing group past everything that waits', () => {
  const run = start({ offsets: at(3), env: { PROVIDER_PORTAL_BACKLOG: 'skip' } });
  assert.equal(run.status, 0, run.stderr);
  assert.deepEqual(run.committed, at(7).sort());
});

test('keep leaves saved positions alone and starts the other partitions at the end', () => {
  const run = start({
    offsets: at(3, { 'pp-booking': booking.slice(0, 2) }),
    env: { PROVIDER_PORTAL_BACKLOG: 'keep' },
  });
  assert.equal(run.status, 0, run.stderr);
  const kept = at(3, { 'pp-booking': booking.slice(0, 2) });
  const added = at(7, { 'pp-booking': booking.slice(2), 'pp-property': property });
  assert.deepEqual(run.committed, [...kept, ...added].sort());
});

test('an unknown decision is refused before anything changes', () => {
  const run = start({ env: { PROVIDER_PORTAL_BACKLOG: 'all' } });
  refused(run, /skip or keep/);
  assert.deepEqual(run.calls, []);
});

test('no access is given while the group is in use, whatever the decision', () => {
  for (const decision of ['', 'skip', 'keep']) {
    const run = start({ offsets: at(3), env: { STATE: 'Stable', PROVIDER_PORTAL_BACKLOG: decision } });
    refused(run, /Stop/);
    assert.deepEqual(run.committed, at(3).sort());
  }
});

test('a new password leaves a connected Provider Portal where it is', () => {
  const run = start({ access: true, offsets: at(3), env: { STATE: 'Stable' } });
  assert.equal(run.status, 0, run.stderr);
  assert.deepEqual(run.committed, at(3).sort());
  assert.ok(run.calls.some(givesAccess));
});

test('a login from before with missing starting points is reported', () => {
  const run = start({ access: true, offsets: at(3, { 'pp-booking': booking.slice(0, 2) }), env: { STATE: 'Stable' } });
  refused(run, /Stop/);
});

test('an incomplete credential or permission inventory refuses changes and preserves positions', () => {
  const offsets = at(3);
  for (const [permissions, credential] of [
    [aclLines('TOPIC', booking[0], 'LITERAL', 'READ'), ''],
    [completeAcl, ''],
    ['', completeCredential],
    [aclLines('TOPIC', booking[0], 'LITERAL', 'READ'), completeCredential],
  ]) {
    const run = start({ offsets, permissions, credential });
    refused(run, /Incomplete or unexpected Provider Portal login/);
    assert.deepEqual(run.committed, offsets.sort());
    assert.equal(run.calls.some((call) => call.includes('--reset-offsets')), false);
  }
});

test('credential and permission lookup failures never move positions or add access', () => {
  for (const call of ['acls*--list*', 'configs*--describe*']) {
    const offsets = at(3);
    const run = start({ offsets, env: { FAIL: call } });
    refused(run, /Cannot verify Provider Portal/);
    assert.deepEqual(run.committed, offsets.sort());
    assert.equal(run.calls.some((made) => made.includes('--reset-offsets')), false);
  }
});
