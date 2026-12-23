import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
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
    const releases = [];
    const gh = (args, input) => {
      if (args[0] === 'release') return JSON.stringify(releases);
      if (args[1] === 'list') return JSON.stringify(pulls);
      assert.equal(args[1], 'create');
      const url = `https://example.test/pull/${pulls.length + 1}`;
      pulls.push({ url, isCrossRepository: false, body: input });
      return url;
    };
    const propose = (text, extra = {}) => proposeRefresh({ cwd, issue: '342', gh, generate: () => Buffer.from(text), ...extra });
    const remote = () => git('ls-remote', 'origin', `refs/heads/${BRANCH}`).split('\t')[0];
    run({ cwd, git, gh, pulls, releases, propose, remote });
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
    if (args[0] === 'release') return '[]';
    assert.equal(args[1], 'list');
    git('push', '-q', 'origin', `main:refs/heads/${BRANCH}`);
    return '[]';
  };
  assert.throws(() => propose('first\n', { gh }), /Another refresh/);
  assert.equal(remote(), git('rev-parse', 'main'));
  assert.equal(pulls.length, 0);
}));

test('an older run cannot replace a refresh pushed while it was generating', () => fixture(({ git, propose, pulls, remote }) => {
  propose('v1\n');
  let newer;
  const generate = () => {
    if (!newer) {
      newer = git('commit-tree', `${remote()}^{tree}`, '-p', remote(), '-m', 'newer refresh');
      git('push', '-q', 'origin', `${newer}:refs/heads/${BRANCH}`);
    }
    return Buffer.from('v1,v2\n');
  };
  assert.throws(() => propose('', { generate }), /Another refresh/);
  assert.equal(remote(), newer);
  assert.equal(pulls.length, 1);
}));

test('a version without a published release stops the refresh', () => fixture(({ propose, releases, remote }) => {
  const text = '### [web/v0.0.4](https://example.test) - 2026-12-23\n';
  releases.push({ tagName: 'web/v0.0.4', isDraft: true });
  assert.throws(() => propose(text), /web\/v0\.0\.4/);
  assert.equal(remote(), '');
  releases[0] = { tagName: 'web/v0.0.4', isDraft: false };
  assert.match(propose(text), /Opened/);
}));

test('a generator that differs from main stops the refresh', () => fixture(({ cwd, git, propose, remote }) => {
  mkdirSync(join(cwd, 'scripts/release'), { recursive: true });
  writeFileSync(join(cwd, 'scripts/release/notes.mjs'), 'old format\n');
  git('add', 'scripts');
  assert.throws(() => propose('first\n'), /generator differs from main/);
  assert.equal(remote(), '');
}));

test('a pull request that appears or closes during the run asks for another run', () => fixture(({ gh, propose, pulls }) => {
  const appeared = args => (args[0] === 'pr' ? '[{"url":"https://example.test/pull/9","isCrossRepository":false}]' : gh(args));
  assert.throws(() => propose('first\n', { gh: appeared }), /run this again/);
  propose('first\n');
  let lists = 0;
  const closed = args => (args[0] === 'pr' && ++lists > 1 ? '[]' : gh(args));
  assert.throws(() => propose('second\n', { gh: closed }), /closed or merged.*run this again/);
  assert.equal(pulls.length, 1);
}));

test('a current changelog names a leftover open pull request', () => fixture(({ propose }) => {
  propose('first\n');
  assert.match(propose('before\n'), /Close .*pull\/1/);
}));

test('unrelated work on the refresh branch is never replaced', () => fixture(({ git, propose, pulls, remote }) => {
  const addWork = parent => {
    const blob = git('rev-parse', 'origin/main:CHANGELOG.md');
    const log = git('rev-parse', `${parent}:CHANGELOG.md`);
    git('read-tree', '--index-output=.git/work-index', parent);
    const env = { ...process.env, GIT_INDEX_FILE: '.git/work-index' };
    const plumb = (...args) => execFileSync('git', args, { cwd: git('rev-parse', '--show-toplevel'), encoding: 'utf8', env }).trim();
    plumb('update-index', '--cacheinfo', `100644,${blob},app.txt`);
    plumb('update-index', '--cacheinfo', `100644,${log},CHANGELOG.md`);
    const tip = git('commit-tree', plumb('write-tree'), '-p', parent, '-m', 'someone else');
    git('push', '-q', 'origin', `${tip}:refs/heads/${BRANCH}`);
    return tip;
  };
  const refused = (text, tip, count) => {
    assert.throws(() => propose(text), /other changes \(app\.txt\)/);
    assert.equal(remote(), tip);
    assert.equal(pulls.length, count);
  };
  const closed = addWork(git('rev-parse', 'origin/main'));
  refused('first\n', closed, 0);
  refused('before\n', closed, 0);
  git('push', '-q', 'origin', `:refs/heads/${BRANCH}`);
  propose('first\n');
  const open = addWork(remote());
  refused('second\n', open, 1);
  refused('first\n', open, 1);
}));

test('unstable output or a missing issue number stops before any push', () => fixture(({ propose, remote }) => {
  let count = 0;
  assert.throws(() => propose('', { generate: () => Buffer.from(String(count++)) }), /changed between runs/);
  assert.throws(() => propose('first\n', { issue: 'abc' }), /issue number/);
  assert.equal(remote(), '');
}));
