import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';

const script = readFileSync(new URL('../../infra/data/provider-portal.sh', import.meta.url), 'utf8');
const removed = 'The Provider Portal login is removed.';

// A broker that keeps one permission and one login in files. FAIL names the call that breaks.
const broker = `kafka-tool() {
  local call="$*"
  case "$call" in
    acls*--list*) state=acl; [[ -f removing ]] && call="second $call" ;;
    configs*--describe*) state=login; [[ -f deleted ]] && call="second $call" ;;
  esac
  if [[ -n "\${FAIL:-}" && "$call" == $FAIL ]]; then echo 'Authentication failed' >&2; return 1; fi
  case "$call" in
    *acls*--list*) cat acl ;;
    *acls*--remove*) touch removing; [[ "\${KEEP:-}" == acl ]] || : > acl ;;
    *configs*--describe*) cat login ;;
    *configs*--delete-config*) touch deleted; [[ "\${KEEP:-}" == login ]] || : > login ;;
  esac
}
`;

function remove(env = {}, { acl = true, login = true } = {}) {
  const cwd = mkdtempSync(join(tmpdir(), 'provider-portal-'));
  try {
    writeFileSync(
      join(cwd, 'acl'),
      acl
        ? 'Current ACLs for resource `ResourcePattern(resourceType=TOPIC, name=rs.cp.pp.x, patternType=LITERAL)`:\n' +
            ' (principal=User:provider-portal, host=*, operation=READ, permissionType=ALLOW)\n'
        : '',
    );
    writeFileSync(
      join(cwd, 'login'),
      login ? "SCRAM credential configs for user-principal 'provider-portal' are SCRAM-SHA-512=iterations=8192\n" : '',
    );
    const testable = script.replace('"/opt/kafka/bin/kafka-$tool.sh"', 'kafka-tool "$tool"');
    assert.notEqual(testable, script);
    const run = spawnSync('bash', ['-s', 'remove'], {
      cwd,
      input: broker + testable,
      encoding: 'utf8',
      env: { ...process.env, DATA_ADMIN_PASSWORD: 'synthetic', ...env },
    });
    const left = readFileSync(join(cwd, 'acl'), 'utf8') + readFileSync(join(cwd, 'login'), 'utf8');
    return { ...run, left };
  } finally {
    rmSync(cwd, { recursive: true, force: true });
  }
}

test('removal takes the permissions and the login away', () => {
  const run = remove();
  assert.equal(run.status, 0, run.stderr);
  assert.match(run.stdout, new RegExp(removed));
  assert.equal(run.left, '');
});

test('removing a login that is already gone succeeds', () => {
  const run = remove({}, { acl: false, login: false });
  assert.equal(run.status, 0, run.stderr);
  assert.match(run.stdout, new RegExp(removed));
});

for (const [name, call] of [
  ['every call', '*'],
  ['the first permission check', 'acls*--list*'],
  ['the permission removal', 'acls*--remove*'],
  ['the last permission check', 'second acls*'],
  ['the first login check', 'configs*--describe*'],
  ['the login removal', 'configs*--delete-config*'],
  ['the last login check', 'second configs*'],
])
  test(`removal is never reported when ${name} fails`, () => {
    const run = remove({ FAIL: call });
    assert.notEqual(run.status, 0);
    assert.doesNotMatch(run.stdout, new RegExp(removed));
    assert.match(run.stderr, /may still have access/);
  });

for (const kept of ['acl', 'login'])
  test(`removal is never reported while the ${kept} is still there`, () => {
    const run = remove({ KEEP: kept });
    assert.notEqual(run.status, 0);
    assert.doesNotMatch(run.stdout, new RegExp(removed));
  });
