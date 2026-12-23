import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { BRANCH, proposeRefresh } from './refresh-changelog-pr.mjs';

function fixture(run) {
  const root = mkdtempSync(join(tmpdir(), 'changelog-pr-'));
  const cwd = join(root, 'clone');
  const git = (...args) => execFileSync('git', args, { cwd, encoding: 'utf8', stdio: 'pipe' }).trim();
  try {
    execFileSync('git', ['init', '-q', '--bare', '-b', 'main', join(root, 'origin.git')]);
    execFileSync('git', ['clone', '-q', join(root, 'origin.git'), cwd], { stdio: 'pipe' });
    git('config', 'user.name', 'Release test');
    git('config', 'user.email', 'release@example.test');
    git('config', 'core.autocrlf', 'false');
    git('checkout', '-q', '-B', 'main');
    writeFileSync(join(cwd, 'CHANGELOG.md'), 'before\n');
    writeFileSync(join(cwd, 'app.txt'), 'app\n');
    git('add', '.');
    git('commit', '-q', '-m', 'start');
    git('push', '-q', 'origin', 'main');
    const pulls = [];
    const gh = (args, input) => {
      if (args[1] === 'list') return JSON.stringify(pulls);
      assert.equal(args[1], 'create');
      const url = `https://example.test/pull/${pulls.length + 1}`;
      pulls.push({ url, isCrossRepository: false, body: input });
      return url;
    };
    const propose = (text, extra = {}) => proposeRefresh({ cwd, issue: '342', gh, generate: () => Buffer.from(text), ...extra });
    const remote = () => git('ls-remote', 'origin', `refs/heads/${BRANCH}`).split('\t')[0];
    run({ cwd, git, pulls, propose, remote });
  } finally { rmSync(root, { recursive: true, force: true }); }
}

test('a current changelog creates no branch and no pull request', () => fixture(({ propose, pulls, remote }) => {
  assert.match(propose('before\n'), /current/);
  assert.equal(remote(), '');
  assert.equal(pulls.length, 0);
}));

test('a stale changelog opens one pull request that changes only the changelog', () => fixture(({ cwd, git, propose, pulls, remote }) => {
  writeFileSync(join(cwd, 'app.txt'), 'unfinished local work\n');
  assert.match(propose('first\n'), /Opened https:\/\/example\.test\/pull\/1/);
  git('fetch', '-q', 'origin', BRANCH);
  assert.equal(git('diff', '--name-only', 'origin/main', remote()), 'CHANGELOG.md');
  assert.equal(git('show', `${remote()}:CHANGELOG.md`), 'first');
  assert.match(pulls[0].body, /^Related #342$/m);
  assert.equal(readFileSync(join(cwd, 'app.txt'), 'utf8'), 'unfinished local work\n');
  assert.equal(git('diff', '--cached', '--name-only'), '');
}));

test('a second release updates the open pull request and a repeat changes nothing', () => fixture(({ git, propose, pulls, remote }) => {
  propose('first\n');
  const first = remote();
  assert.match(propose('second\n'), /Updated/);
  const second = remote();
  git('merge-base', '--is-ancestor', first, second);
  assert.match(propose('second\n'), /already up to date/);
  assert.equal(remote(), second);
  assert.equal(pulls.length, 1);
}));

test('a leftover branch from a closed pull request restarts from main', () => fixture(({ git, propose, pulls, remote }) => {
  propose('first\n');
  pulls.length = 0;
  assert.match(propose('second\n'), /Opened/);
  assert.equal(git('rev-parse', `${remote()}^`), git('rev-parse', 'origin/main'));
}));

test('a refresh that finishes first is never overwritten', () => fixture(({ git, propose, pulls, remote }) => {
  const gh = args => {
    assert.equal(args[1], 'list');
    git('push', '-q', 'origin', `main:refs/heads/${BRANCH}`);
    return '[]';
  };
  assert.throws(() => propose('first\n', { gh }), /Another refresh/);
  assert.equal(remote(), git('rev-parse', 'main'));
  assert.equal(pulls.length, 0);
}));

test('unstable output or a missing issue number stops before any push', () => fixture(({ propose, remote }) => {
  let count = 0;
  assert.throws(() => propose('', { generate: () => Buffer.from(String(count++)) }), /changed between runs/);
  assert.throws(() => propose('first\n', { issue: 'abc' }), /issue number/);
  assert.equal(remote(), '');
}));
