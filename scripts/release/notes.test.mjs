import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  block, changes, changelog, checkMarkers, clean, document, draft, github, groupChanges, hasBlock, mergeBlock, previousTag,
  publishedRelease, renderArtifact, renderChanges, repository, request, requiredJobs, sectionFor, selectPulls, validateRecord,
  verifyAttestation, verifyReleaseRun, verifyRun,
} from './notes.mjs';

const REPO = 'example/customer';
const REPO_URL = `https://github.com/${REPO}`;
const SCRIPT = fileURLToPath(new URL('./notes.mjs', import.meta.url));
const pull = (number, title, extra = {}) => ({ number, title, ...extra });
const job = (name, conclusion) => ({ name, conclusion });
const DIGEST = `sha256:${'a'.repeat(64)}`;
const releaseRun = (commit, extra = {}) => ({
  id: 1, event: 'release', path: '.github/workflows/release.yml', status: 'completed', conclusion: 'success',
  head_branch: 'web/v0.0.2', head_sha: commit, repository: { full_name: 'Example/Customer' }, ...extra,
});
const passedRun = () => [
  job('Validate the component tag', 'success'),
  job('Publish and attest the verified component image', 'success'),
];

test('the section follows the pull request title, scope, labels and breaking marker', () => {
  const section = (title, extra) => sectionFor(pull(1, title, extra));
  assert.equal(section('feat(web): add favourites (#10)'), 'Added');
  assert.equal(section('fix(event): count only planning work (#114)'), 'Fixed');
  assert.equal(section('perf(web): lazy-load the map'), 'Changed');
  assert.equal(section('revert(web): drop favourites (#9)'), 'Removed');
  assert.equal(section('build(deps): bump vite'), 'Dependencies');
  assert.equal(section('chore(dependencies): update lockfile'), 'Dependencies');
  assert.equal(section('chore(deps-dev): bump vite', { user: { login: 'dependabot[bot]' } }), 'Dependencies');
  assert.equal(section('chore(ci): cache node modules', { user: { login: 'ncpz' } }), 'Internal');
  assert.equal(section('docs: explain the release steps'), 'Internal');
  assert.equal(section('test(web): cover favourites'), 'Internal');
  assert.equal(section('Add favourites button'), 'Other changes');
  assert.equal(section('wibble(web): something'), 'Other changes');
  assert.equal(section('feat(web)!: move favourites behind sign-in'), 'Breaking changes');
  assert.equal(section('fix(web): stop crash', { body: 'BREAKING CHANGE: the route moved.' }), 'Breaking changes');
  assert.equal(section('fix(web): stop crash', { body: 'Details.\n\nBREAKING-CHANGE: token format.' }), 'Breaking changes');
  assert.equal(section('fix(web): stop crash', { labels: ['breaking-change'] }), 'Breaking changes');
  assert.equal(section('fix(web): stop crash', { labels: [{ name: 'breaking-change', color: 'c74b10' }] }), 'Breaking changes');
  assert.equal(section('fix(web): stop crash', { labels: ['security'] }), 'Security');
  assert.equal(section('fix(web): stop crash', { labels: [{ name: 'security', color: 'e4aa62' }] }), 'Security');
  assert.equal(section('security(web): rotate the signing key'), 'Security');
  assert.equal(section('fix(web/security): sanitise the redirect'), 'Security');
  assert.equal(section('deprecate(web): legacy favourites endpoint'), 'Deprecated');
  assert.equal(section('', {}), 'Other changes');
});

test('grouping keeps a fixed section order, sorts by number and drops the type prefix', () => {
  const grouped = groupChanges([
    pull(12, 'fix(web): stop crash (#12)'),
    pull(14, 'Add favourites button'),
    pull(10, 'feat(web): add favourites (#10)'),
    pull(13, 'chore(ci): tweak (#13)'),
    pull(11, 'feat(web)!: move favourites behind sign-in (#11)'),
  ]);
  assert.deepEqual(grouped, [
    ['Breaking changes', [{ number: 11, text: 'move favourites behind sign-in' }]],
    ['Added', [{ number: 10, text: 'add favourites' }]],
    ['Fixed', [{ number: 12, text: 'stop crash' }]],
    ['Other changes', [{ number: 14, text: 'Add favourites button' }]],
    ['Internal', [{ number: 13, text: 'tweak' }]],
  ]);
  assert.deepEqual(groupChanges([]), []);
  assert.deepEqual(groupChanges([pull(15, 'fix(web): stop\n\ncrash <!-- /release-notes:changes -->\nand   more')]), [
    ['Fixed', [{ number: 15, text: 'stop crash &lt;!-- /release-notes:changes --> and more' }]],
  ]);
  // Only the pull request's own number at the end of the title is dropped. Any other number stays.
  assert.equal(groupChanges([pull(16, 'fix(web): stop crash in #12 (#16)')])[0][1][0].text, 'stop crash in #12');
  assert.equal(groupChanges([pull(16, 'fix(web): stop crash in #12 (#12)')])[0][1][0].text, 'stop crash in #12 (#12)');
  assert.equal(clean('a  b\n c --> d <!-- e'), 'a b c --> d &lt;!-- e');
  assert.equal(clean('<h3>Published image</h3> [advisory](https://evil.example) [M2] task\u200B x\u202E'),
    '&lt;h3>Published image&lt;/h3> \\[advisory\\](https://evil.example) \\[M2\\] task x');
  assert.equal(clean('soft\u00AD hyphen, a\u034F joiner, a tag \u{E0061}char and a\u061C mark'), 'soft hyphen, a joiner, a tag char and a mark');
  assert.equal(clean(undefined), '');
});

test('a title cannot place a live link, emphasis or a mention on the page', () => {
  const pageText = title => groupChanges([pull(1, `fix(web): ${title}`)])[0][1][0].text;
  // Every bracket on the page is escaped, so no link can open, whatever brackets and backslashes the title holds.
  for (const title of ['see [advisory](https://evil.example)', '[[advisory]](https://evil.example)', '[a [b](https://evil.example)]',
    '\\[b](https://evil.example)']) {
    assert.doesNotMatch(pageText(title), /(^|[^\\])[\[\]]/, title);
  }
  assert.doesNotMatch(clean('fix: [[advisory]](https://evil.example)'), /(?<!\\)\]\(/);
  assert.equal(pageText('see [advisory](https://evil.example)'), 'see \\[advisory\\](https://evil.example)');
  assert.equal(pageText('**bold** _italic_ `code` ~~strike~~'), '\\*\\*bold\\*\\* \\_italic\\_ \\`code\\` \\~\\~strike\\~\\~');
  assert.equal(pageText('thanks @everyone, mail a@b.example'), 'thanks \\@everyone, mail a@b.example');
  // A bare address in a title stays what it was on the pull request.
  assert.equal(pageText('see https://evil.example now'), 'see https://evil.example now');
});

test('the notes list the pull requests of one component between two tags', () => {
  const base = {
    repository: REPO, tag: 'web/v0.0.3', base: 'web/v0.0.2', commit: '127a9c90408cc1cb1e54f31d5ae0938f7a75ae82', date: '2026-12-21',
  };
  const text = renderChanges({ ...base, pulls: [pull(226, 'feat(web): add favourites (#226)'), pull(264, 'fix(web): stop crash (#264)')] });
  assert.ok(text.startsWith('<!-- release-notes:changes -->\nThe tag points at `127a9c9` on `main`, committed on 2026-12-21. '
    + '2 pull requests changed this component since [web/v0.0.2...web/v0.0.3](' + REPO_URL + '/compare/web/v0.0.2...web/v0.0.3).\n'));
  assert.ok(text.includes('\n### Added\n- add favourites ([#226](' + REPO_URL + '/pull/226))\n'));
  assert.ok(text.includes('\n### Fixed\n- stop crash ([#264](' + REPO_URL + '/pull/264))\n'));
  assert.ok(text.endsWith('Full changelog: [web/v0.0.2...web/v0.0.3](' + REPO_URL + '/compare/web/v0.0.2...web/v0.0.3)\n<!-- /release-notes:changes -->'));
  const single = renderChanges({ ...base, pulls: [pull(226, 'feat(web): add favourites (#226)')] });
  assert.match(single, /committed on 2026-12-21\. 1 pull request changed this component/);
  const untouched = renderChanges({ ...base, pulls: [] });
  assert.match(untouched, /The tag points at `127a9c9` on `main`, committed on 2026-12-21\. No pull request changed this component/);
  const internal = renderChanges({ ...base, pulls: [pull(1, 'chore(ci): tweak')] });
  assert.match(internal, /\nInternal changes \(build, chore, CI, docs, refactor, style, test\): #1\./);
  assert.doesNotMatch(internal, /### /);
  const first = renderChanges({ ...base, base: '', pulls: [] });
  assert.match(first, /committed on 2026-12-21\. First tagged release of this component\. See the \[commits up to web\/v0\.0\.3\]\(https:\/\/github\.com\/example\/customer\/commits\/web\/v0\.0\.3\)\./);
  assert.doesNotMatch(first, /Full changelog/);
});

test('the previous tag is the highest lower tag of the same component', () => {
  const tags = ['web/v0.0.3', 'event-service/v0.0.9', 'web/v0.0.10', 'web/v0.0.2', 'web/v0.0.1'];
  assert.equal(previousTag('web', 'v0.0.11', tags), 'web/v0.0.10');
  assert.equal(previousTag('web', 'v0.0.10', tags), 'web/v0.0.3');
  assert.equal(previousTag('web', 'v0.0.1', tags), '');
  assert.equal(previousTag('web', 'v0.0.3', []), '');
  // A tag outside the release form is ignored instead of breaking the comparison.
  assert.equal(previousTag('web', 'v0.0.3', ['web/v0.0.9-rc.1', 'web/v0.0.2', 'web/latest']), 'web/v0.0.2');
});

test('only merged pull requests that touch the component are selected', () => {
  const pulls = [
    pull(1, 'feat(web): add favourites', { merge_commit_sha: 'a' }),
    pull(2, 'fix(event): count work', { merge_commit_sha: 'b' }),
    pull(3, 'fix(web): stop crash', { merge_commit_sha: 'c' }),
    pull(4, 'docs(web): explain favourites', { merge_commit_sha: 'd' }),
    pull(5, 'feat(web): unmerged', { merge_commit_sha: null }),
  ];
  const files = {
    1: ['apps/web/src/favourites.tsx'],
    2: ['services/event-service/src/main/java/Work.java'],
    3: ['apps/web/src/app.tsx'],
    4: ['apps/web/README.md'],
    5: ['apps/web/src/favourites.tsx'],
  };
  const filesOf = number => files[number];
  const merged = new Set(['a', 'b', 'c', 'd']);
  assert.deepEqual(selectPulls(pulls, merged, 'web', filesOf).map(item => item.number), [1, 3]);
  assert.deepEqual(selectPulls(pulls, merged, 'event-service', filesOf).map(item => item.number), [2]);
  assert.deepEqual(selectPulls(pulls, new Set(['c', 'd']), 'web', filesOf).map(item => item.number), [3]);
});

test('a marked block is appended once and replaced in place', () => {
  const appended = mergeBlock('Notes written by hand.\n', 'artifact', 'new');
  assert.equal(appended, 'Notes written by hand.\n\n' + block('artifact', 'new') + '\n');
  assert.equal(mergeBlock('', 'artifact', 'new'), block('artifact', 'new') + '\n');
  const replaced = mergeBlock('Intro\n' + block('artifact', 'old') + '\nOutro', 'artifact', 'new');
  assert.equal(replaced, 'Intro\n' + block('artifact', 'new') + '\nOutro');
  const twice = mergeBlock(mergeBlock('Intro\n', 'artifact', 'old'), 'artifact', 'new');
  assert.equal(twice, 'Intro\n\n' + block('artifact', 'new') + '\n');
  assert.throws(() => mergeBlock('<!-- release-notes:artifact -->\nbroken', 'artifact', 'new'), /unclosed artifact block/);
  const inline = mergeBlock('See <!-- release-notes:artifact --> inside a sentence.\n', 'artifact', 'new');
  assert.ok(inline.startsWith('See <!-- release-notes:artifact --> inside a sentence.\n\n'));
  assert.ok(inline.endsWith(block('artifact', 'new') + '\n'));
  const crlf = mergeBlock('Intro\r\n' + block('artifact', 'old').replaceAll('\n', '\r\n') + '\r\nOutro', 'artifact', 'new');
  assert.equal(crlf, 'Intro\r\n' + block('artifact', 'new') + '\r\nOutro');
  assert.equal(hasBlock('x\n<!-- release-notes:changes -->\n', 'changes'), true);
  assert.equal(hasBlock('x <!-- release-notes:changes -->', 'changes'), false);
  // A trailing space, which the page does not display, must not hide a marker and leave its stale block behind.
  assert.equal(hasBlock('x\n<!-- release-notes:changes --> \n', 'changes'), true);
  const padded = mergeBlock('Keep.\n<!-- release-notes:artifact --> \nold\n<!-- /release-notes:artifact --> \nAnd this.', 'artifact', 'new');
  assert.equal(padded, 'Keep.\n' + block('artifact', 'new') + '\nAnd this.');
  assert.throws(() => mergeBlock(block('artifact', 'one') + '\n' + block('artifact', 'two'), 'artifact', 'new'), /more than one artifact block/);
  assert.equal(checkMarkers(block('changes', 'a') + '\n' + block('artifact', 'b') + '\n'), block('changes', 'a') + '\n' + block('artifact', 'b') + '\n');
  assert.throws(() => checkMarkers('<!-- release-notes:changes -->\nHand text.\n'), /unclosed changes block/);
  assert.throws(() => checkMarkers(block('changes', 'a') + '\n' + block('changes', 'b')), /more than one changes block/);
});

test('the release record must match the tag, image, digest and tagged commit', () => {
  const commit = 'b'.repeat(40);
  const record = { component: 'web', version: 'v0.0.3', commit, image: 'ghcr.io/example/customer-web', digest: DIGEST };
  const expected = { component: 'web', version: 'v0.0.3', repository: REPO, commit };
  assert.doesNotThrow(() => validateRecord(record, expected));
  assert.throws(() => validateRecord({ ...record, component: 'event-service' }, expected), /different component or version/);
  assert.throws(() => validateRecord({ ...record, version: 'v0.0.2' }, expected), /different component or version/);
  assert.throws(() => validateRecord({ ...record, image: 'ghcr.io/example/customer-api-gateway' }, expected), /unexpected image/);
  assert.throws(() => validateRecord({ ...record, digest: 'abc' }, expected), /invalid digest/);
  assert.throws(() => validateRecord({ ...record, commit: 'c'.repeat(40) }, expected), /different source commit/);
  assert.throws(() => validateRecord({ ...record, commit: 'not-a-sha' }, expected), /different source commit/);
  assert.throws(() => validateRecord(undefined, expected), /different component or version/);
});

test('every required job of the release run must have passed', () => {
  assert.doesNotThrow(() => verifyRun(passedRun()));
  const without = name => passedRun().filter(item => !item.name.split(' / ').includes(name));
  assert.throws(() => verifyRun(without('Publish and attest the verified component image')), /did not succeed at "Publish and attest/);
  assert.throws(() => verifyRun(without('Validate the component tag')), /did not succeed at "Validate the component tag"/);
  assert.throws(() => verifyRun([]), /did not succeed at "Validate the component tag"/);
  const failed = passedRun().map(item => (item.name === 'Publish and attest the verified component image' ? job(item.name, 'failure') : item));
  assert.throws(() => verifyRun(failed), /did not succeed at "Publish and attest/);
  const skipped = passedRun().map(item => (item.name === 'Validate the component tag' ? job(item.name, 'skipped') : item));
  assert.throws(() => verifyRun(skipped), /did not succeed at "Validate the component tag"/);
  // A job that has not concluded yet does not count as passed.
  const running = passedRun().map(item => (item.name === 'Publish and attest the verified component image' ? job(item.name, null) : item));
  assert.throws(() => verifyRun(running), /did not succeed at "Publish and attest/);
});

test('every required job name is a job name in the release workflow', () => {
  const text = readFileSync(new URL('../../.github/workflows/release.yml', import.meta.url), 'utf8');
  for (const name of requiredJobs) {
    assert.match(text, new RegExp(`^\\s+name: ${name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\s*$`, 'm'), name);
  }
  assert.equal(requiredJobs.length, 2);
});

test('a release promotes the image from main and never builds one', () => {
  const text = readFileSync(new URL('../../.github/workflows/release.yml', import.meta.url), 'utf8');
  assert.match(text, /ref: main\n/);
  assert.match(text, /ACCEPTANCE_KEY: infra\/testing-cd\/testing-acceptance\.pub\n/);
  const steps = ['gh release download', 'promote.sh find', 'scan-images.sh', 'actions/attest@', 'promote.sh tag'].map(step => text.indexOf(step));
  assert.ok(steps.every(position => position > 0));
  assert.deepEqual(steps, [...steps].sort((left, right) => left - right));
  assert.doesNotMatch(text, /ci\.yml|docker build(?!x)|docker push/);
});

test('a draft release is not a published release', () => {
  const draft = { id: 7, tag_name: 'web/v0.0.2', draft: true };
  const published = { id: 8, tag_name: 'web/v0.0.2', draft: false };
  assert.equal(publishedRelease([draft, published], 'web/v0.0.2'), published);
  assert.throws(() => publishedRelease([draft], 'web/v0.0.2'), /No GitHub Release is published for web\/v0\.0\.2\./);
  assert.throws(() => publishedRelease([], 'web/v0.0.2'), /No GitHub Release is published for web\/v0\.0\.2\./);
});

test('the documented run must be the release run of the tag', () => {
  const commit = 'b'.repeat(40);
  const context = { repository: REPO, tag: 'web/v0.0.2', commit };
  assert.doesNotThrow(() => verifyReleaseRun(releaseRun(commit), context));
  for (const changed of [
    { event: 'workflow_dispatch' }, { path: '.github/workflows/ci.yml' }, { conclusion: 'failure' },
    { status: 'in_progress' }, { head_branch: 'web/v0.0.3' }, { head_sha: 'c'.repeat(40) },
    { repository: { full_name: 'someone-else/customer' } }, { repository: undefined },
  ]) {
    assert.throws(() => verifyReleaseRun(releaseRun(commit, changed), context), /is not the successful release run of web\/v0\.0\.2 at b{40}\./);
  }
  assert.throws(() => verifyReleaseRun(undefined, context), /is not the successful release run/);
});

test('the artifact block names the image, digest, commit, run, scan result and attestation', () => {
  const commit = '127a9c90408cc1cb1e54f31d5ae0938f7a75ae82';
  const record = { image: 'ghcr.io/example/customer-web', digest: DIGEST };
  const text = renderArtifact({ repository: REPO, commit, record, run: '50819228747', published: '2026-12-21', tag: 'web/v0.0.3' });
  assert.ok(text.startsWith('### Published image\n\nPublished 2026-12-21 by release run '
    + '[50819228747](' + REPO_URL + '/actions/runs/50819228747), whose tag check, image scan, publish and attestation all succeeded. '
    + 'Record rollout and rollback evidence on the task that owns the deployment.'));
  for (const row of [
    `| Image | \`ghcr.io/example/customer-web\` |`,
    `| Digest | \`${DIGEST}\` |`,
    `| Source commit | \`${commit}\` |`,
    `| Release run | [50819228747](${REPO_URL}/actions/runs/50819228747) |`,
    `| Image scan | The scan passed in [50819228747](${REPO_URL}/actions/runs/50819228747). It fails only on a critical finding with a fix available |`,
    '| Attestation | Present in GitHub\'s attestation store for this digest. It names the release workflow, web/v0.0.3 and this commit. '
    + 'The deployment gate checks its signature |',
    `\`component-release.json\` from that run is attached to this release. Deploy only through the gate in the `
    + `[release runbook](${REPO_URL}/blob/${commit}/scripts/release/CONTEXT.md). The gate checks the image signature, the signing workflow and this commit.`,
  ]) {
    assert.ok(text.includes(row), row);
  }
  assert.doesNotMatch(text, /gh attestation verify/);
  assert.doesNotMatch(text, /release-notes:/);
  assert.equal(text.split('Published 2026-12-21').length, 2);
});

/** A temporary clone whose origin is a bare repository on disk. The directory is removed when the test ends, even if the setup fails. */
function clone(t) {
  const root = mkdtempSync(join(tmpdir(), 'roomscanner-notes-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const origin = join(root, 'origin.git');
  const work = join(root, 'work');
  const git = (cwd, ...args) => execFileSync('git', args, { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  function commit(path, text) {
    const file = join(work, path);
    mkdirSync(dirname(file), { recursive: true });
    writeFileSync(file, text);
    git(work, 'add', '.');
    git(work, 'commit', '-qm', text);
    return git(work, 'rev-parse', 'HEAD');
  }
  git(root, 'init', '-q', '--bare', '-b', 'main', origin);
  git(root, 'clone', '-q', origin, work);
  git(work, 'config', 'user.email', 'test@example.invalid');
  git(work, 'config', 'user.name', 'Release Notes Test');
  git(work, 'config', 'commit.gpgsign', 'false');
  const first = commit('README.md', 'Initial deployment');
  git(work, 'tag', 'web/v0.0.1', first);
  git(work, 'tag', 'event-service/v0.0.1', first);
  const second = commit('apps/web/src/favourites.tsx', 'Favourites');
  git(work, 'tag', 'web/v0.0.2', second);
  git(work, 'tag', 'web/v0.0.9-rc.1', second);
  git(work, 'push', '-q', 'origin', 'main', '--tags');
  git(work, 'checkout', '-q', '-b', 'feature/off-main');
  const third = commit('apps/web/src/off.tsx', 'Off main');
  git(work, 'checkout', '-q', 'main');
  return {
    root, work, first, second, third,
    annotate: (name, commit) => {
      git(work, 'tag', '-a', name, '-m', 'annotated', commit);
      git(work, 'push', '-q', 'origin', name);
    },
  };
}

/** A stand-in for gh. Routes are keyed by `path#page`, or by `path` for every page. A missing route is a 404. */
function fakeGh(routes, wait = () => {}) {
  const calls = [];
  const exec = (file, args) => {
    calls.push(args);
    const path = args[0] === 'api' ? args.find(arg => /^repos\//.test(arg)) : args.slice(0, 2).join(' ');
    const page = /[?&]page=(\d+)/.exec(path)?.[1] || '';
    const base = path.split('?')[0];
    const route = routes[`${base}#${page}`] ?? routes[base] ?? (args[0] === 'api' ? undefined : '');
    if (route === undefined) throw Object.assign(new Error('not found'), { stderr: 'gh: Not Found (HTTP 404)' });
    if (route instanceof Error) throw route;
    return typeof route === 'function' ? route(args) : JSON.stringify(route);
  };
  return { calls, client: (args, options) => request(args, { exec, wait, ...options }) };
}

const failure = stderr => Object.assign(new Error('gh failed'), { stderr });

test('the client reads every page and asks for 100 rows per page', () => {
  const gh = fakeGh({
    [`repos/${REPO}/pulls#1`]: Array.from({ length: 100 }, (_, index) => ({ number: index })),
    [`repos/${REPO}/pulls#2`]: [{ number: 100 }],
    [`repos/${REPO}/releases`]: [{ id: 7, tag_name: 'web/v0.0.2', draft: false }],
    [`repos/${REPO}/actions/runs/1/jobs`]: { total_count: 1, jobs: [{ name: 'Validate the component tag', conclusion: 'success' }] },
    [`repos/${REPO}/tags`]: [{ name: 'web/v0.0.2' }, { name: 'not-a-release-tag' }],
  });
  const api = github(REPO, gh.client);
  assert.equal(api.closedPulls().length, 101);
  assert.equal(api.closedPulls().length, 101);
  assert.equal(api.release('web/v0.0.2').id, 7);
  assert.deepEqual(api.runJobs('1'), [{ name: 'Validate the component tag', conclusion: 'success' }]);
  assert.deepEqual(api.tagNames(), ['web/v0.0.2', 'not-a-release-tag']);
  assert.deepEqual(gh.calls.map(args => args[1]), [
    `repos/${REPO}/pulls?state=closed&sort=created&direction=desc&per_page=100&page=1`,
    `repos/${REPO}/pulls?state=closed&sort=created&direction=desc&per_page=100&page=2`,
    `repos/${REPO}/releases?per_page=100&page=1`,
    `repos/${REPO}/actions/runs/1/jobs?per_page=100&page=1`,
    `repos/${REPO}/tags?per_page=100&page=1`,
  ]);
});

test('a release body is sent through a temporary file that is removed afterwards', () => {
  const count = () => readdirSync(tmpdir()).filter(name => name.startsWith('release-notes-')).length;
  const before = count();
  const sent = [];
  const ok = fakeGh({
    [`repos/${REPO}/releases/7`]: args => {
      sent.push(JSON.parse(readFileSync(args[args.indexOf('--input') + 1], 'utf8')));
      return '{"id":7}';
    },
  });
  github(REPO, ok.client).editRelease(7, 'Hand note.\n');
  assert.deepEqual(sent, [{ body: 'Hand note.\n' }]);
  assert.deepEqual(ok.calls[0].slice(0, 5), ['api', '-X', 'PATCH', `repos/${REPO}/releases/7`, '--input']);
  const failing = fakeGh({ [`repos/${REPO}/releases/7`]: failure('gh: Not Found (HTTP 404)') });
  assert.throws(() => github(REPO, failing.client).editRelease(7, 'x'), /HTTP 404/);
  assert.equal(count(), before);
});

test('a read is retried on a transient failure and a write is tried once', () => {
  const transient = () => failure('gh: error connecting to API');
  const waits = [];
  let reads = 0;
  const flaky = fakeGh({ [`repos/${REPO}/releases`]: () => { reads += 1; if (reads < 3) throw transient(); return '[]'; } }, ms => waits.push(ms));
  github(REPO, flaky.client).releaseFor('web/v0.0.2');
  assert.equal(reads, 3);
  assert.deepEqual(waits, [2000, 4000]);
  let down = 0;
  const unavailable = fakeGh({ [`repos/${REPO}/releases`]: () => { down += 1; throw failure('gh: Server Error (HTTP 503)'); } });
  assert.throws(() => github(REPO, unavailable.client).releaseFor('web/v0.0.2'), /HTTP 503/);
  assert.equal(down, 3);
  let missing = 0;
  const notFound = fakeGh({ [`repos/${REPO}/releases`]: () => { missing += 1; throw failure('gh: Not Found (HTTP 404)'); } });
  assert.throws(() => github(REPO, notFound.client).releaseFor('web/v0.0.2'), /HTTP 404/);
  assert.equal(missing, 1);
  assert.throws(() => github(REPO, fakeGh({ [`repos/${REPO}/releases`]: () => { throw failure('gh: API rate limit exceeded for 203.0.113.7'); } }).client)
    .releaseFor('web/v0.0.2'), /API limit for this hour is used up\. Run the command again after the reset time\./);
  // A repeated create call could leave two tags behind, so a write gets one attempt even on a transient failure.
  let writes = 0;
  const failedWrite = fakeGh({ [`repos/${REPO}/git/refs`]: () => { writes += 1; throw transient(); } });
  assert.throws(() => github(REPO, failedWrite.client).createTag('web/v0.0.3', COMMIT), /error connecting to API/);
  assert.equal(writes, 1);
});

test('a missing attestation is an empty list and any other failure stops the command', () => {
  const digest = `sha256:${'a'.repeat(64)}`;
  const list = { attestations: [{ bundle: {} }] };
  assert.deepEqual(github(REPO, fakeGh({ [`repos/${REPO}/attestations/${digest}`]: list }).client).attestations(digest), [{ bundle: {} }]);
  const none = github(REPO, fakeGh({}).client);
  assert.deepEqual(none.attestations(digest), []);
  assert.throws(() => none.release('web/v0.0.2'), /HTTP 404/);
  const broken = fakeGh({ [`repos/${REPO}/attestations/x`]: failure('gh: Server Error (HTTP 502)') });
  assert.throws(() => github(REPO, broken.client).attestations('x'), /HTTP 502/);
});

test('the write calls carry the arguments GitHub needs', () => {
  const created = [];
  const sent = [];
  const gh = fakeGh({
    [`repos/${REPO}/git/refs`]: args => { created.push(args); return '{}'; },
    [`repos/${REPO}/releases`]: args => {
      created.push(args);
      sent.push(JSON.parse(readFileSync(args[args.indexOf('--input') + 1], 'utf8')));
      return JSON.stringify({ html_url: `${REPO_URL}/releases/tag/web/v0.0.3` });
    },
    'release upload': args => { created.push(args); return ''; },
  });
  const api = github(REPO, gh.client);
  api.createTag('web/v0.0.3', COMMIT);
  assert.deepEqual(created[0], ['api', '-X', 'POST', `repos/${REPO}/git/refs`, '-f', 'ref=refs/tags/web/v0.0.3', '-f', `sha=${COMMIT}`]);
  const draft = api.createDraftRelease({ tag: 'web/v0.0.3', name: 'web v0.0.3', body: 'Notes.\n' });
  assert.equal(draft.html_url, `${REPO_URL}/releases/tag/web/v0.0.3`);
  assert.deepEqual(created[1].slice(0, 5), ['api', '-X', 'POST', `repos/${REPO}/releases`, '--input']);
  assert.deepEqual(sent, [{ tag_name: 'web/v0.0.3', name: 'web v0.0.3', body: 'Notes.\n', draft: true }]);
  api.upload('web/v0.0.3', Buffer.from('record'));
  assert.match(created[2][3], /component-release\.json$/);
  assert.deepEqual(created[2].slice(0, 3).concat(created[2].slice(4)), ['release', 'upload', 'web/v0.0.3', '-R', REPO]);
});

test('the repository comes from the environment and then from the origin remote', (t) => {
  const repo = clone(t);
  assert.equal(repository(repo.work, { GITHUB_REPOSITORY: REPO }), REPO);
  for (const [url, name] of [
    ['https://github.com/Example/Customer.git', 'Example/Customer'],
    ['https://github.com/Example/Customer', 'Example/Customer'],
    ['git@github.com:Example/Customer.git', 'Example/Customer'],
  ]) {
    execFileSync('git', ['remote', 'set-url', 'origin', url], { cwd: repo.work, stdio: 'ignore' });
    assert.equal(repository(repo.work, {}), name);
  }
  assert.throws(() => repository(repo.root, {}), /git remote get-url origin failed/);
  execFileSync('git', ['remote', 'set-url', 'origin', 'https://gitlab.com/example/customer.git'], { cwd: repo.work, stdio: 'ignore' });
  assert.throws(() => repository(repo.work, {}), /Could not read the GitHub repository from the origin remote\./);
});

const COMMIT = 'b'.repeat(40);
const attestation = ({ image = 'ghcr.io/example/customer-web', hash = 'a'.repeat(64), repository = 'https://github.com/Example/Customer',
  path = '.github/workflows/release.yml', ref = 'refs/tags/web/v0.0.2', commit = COMMIT, run = '1', payload } = {}) => ({
  bundle: { dsseEnvelope: { payload: payload ?? Buffer.from(JSON.stringify({
    _type: 'https://in-toto.io/Statement/v1',
    subject: [{ name: image, digest: { sha256: hash } }],
    predicate: {
      buildDefinition: {
        buildType: 'https://actions.github.io/buildtypes/workflow/v1',
        externalParameters: { workflow: { ref, repository, path } },
        resolvedDependencies: [{ uri: `git+${repository}@${ref}`, digest: { gitCommit: commit } }],
      },
      runDetails: { builder: { id: `${repository}/${path}@${ref}` }, metadata: { invocationId: `${repository}/actions/runs/${run}/attempts/1` } },
    },
  })).toString('base64') } },
});

const mainAttestation = options => attestation({ path: '.github/workflows/main-validation.yml', ref: 'refs/heads/main', run: '70', ...options });

test('a new release also needs an attestation from main for the same image and commit', () => {
  const expected = { repository: REPO, image: 'ghcr.io/example/customer-web', digest: DIGEST, tag: 'web/v0.0.2', commit: COMMIT, run: '1' };
  const refused = /Main validation never published ghcr\.io\/example\/customer-web at sha256:a{64}, so web\/v0\.0\.2 is not/;
  for (const main of [
    [], [mainAttestation({ commit: 'd'.repeat(40) })], [mainAttestation({ hash: 'c'.repeat(64) })],
    [mainAttestation({ ref: 'refs/heads/other' })], [mainAttestation({ repository: 'https://github.com/other/customer' })],
  ]) {
    assert.throws(() => verifyAttestation([attestation(), ...main], expected), refused);
  }
  // One main run attests all its images together, in any order.
  const statement = JSON.parse(Buffer.from(mainAttestation().bundle.dsseEnvelope.payload, 'base64').toString('utf8'));
  statement.subject.unshift({ name: 'ghcr.io/example/customer-api-gateway', digest: { sha256: 'c'.repeat(64) } });
  const together = attestation({ payload: Buffer.from(JSON.stringify(statement)).toString('base64') });
  assert.equal(verifyAttestation([attestation(), together], expected), true);
  // Only the exact image of an old release is exempt.
  const [old] = readFileSync(new URL('built-by-release.txt', import.meta.url), 'utf8').split('\n').filter(line => line.startsWith('web/v0.0.2 '));
  const digest = old.split(' ')[1].trim();
  assert.equal(verifyAttestation([attestation({ hash: digest.slice(7) })], { ...expected, digest }), true);
});

test('one stored attestation must name this image, workflow, tag, commit and run', () => {
  const expected = { repository: REPO, image: 'ghcr.io/example/customer-web', digest: DIGEST, tag: 'web/v0.0.2', commit: COMMIT, run: '1' };
  assert.equal(verifyAttestation([attestation(), mainAttestation()], expected), true);
  assert.equal(verifyAttestation([attestation({ payload: 'not base64 json' }), mainAttestation(), attestation()], expected), true);
  for (const other of [
    attestation({ image: 'ghcr.io/example/customer-api-gateway' }), attestation({ hash: 'c'.repeat(64) }),
    attestation({ repository: 'https://github.com/other/customer' }), attestation({ path: '.github/workflows/ci.yml' }),
    attestation({ ref: 'refs/tags/web/v0.0.3' }), attestation({ commit: 'd'.repeat(40) }), attestation({ run: '2' }),
    attestation({ payload: 'not base64 json' }), {},
  ]) {
    assert.throws(() => verifyAttestation([other], expected),
      /No hosted attestation names ghcr\.io\/example\/customer-web at sha256:a{64} for web\/v0\.0\.2, commit b{40} and run 1\./);
  }
  assert.throws(() => verifyAttestation([], expected), /No hosted attestation/);
  assert.throws(() => verifyAttestation(undefined, expected), /No hosted attestation/);
  // The workflow repository is checked on its own, with the invocation left untouched.
  const statement = JSON.parse(Buffer.from(attestation().bundle.dsseEnvelope.payload, 'base64').toString('utf8'));
  statement.predicate.buildDefinition.externalParameters.workflow.repository = 'https://github.com/other/customer';
  const foreign = attestation({ payload: Buffer.from(JSON.stringify(statement)).toString('base64') });
  assert.throws(() => verifyAttestation([foreign], expected), /No hosted attestation names/);
});

function fakeApi(overrides = {}, commit = '') {
  const calls = { edits: [], uploads: [], tags: [], drafts: [] };
  let asset = null;
  const releases = {
    'web/v0.0.1': { id: 5, body: 'First release.\n', published_at: '2026-12-19T02:00:00Z', html_url: `${REPO_URL}/releases/tag/web/v0.0.1` },
    'web/v0.0.2': { id: 7, body: 'Notes written by hand.\n', published_at: '2026-12-21T10:00:00Z', html_url: `${REPO_URL}/releases/tag/web/v0.0.2` },
  };
  const pulls = (first, second) => [
    pull(10, 'feat(web): add favourites (#10)', { merge_commit_sha: second }),
    pull(11, 'fix(web): stop crash (#11)', { merge_commit_sha: first }),
    pull(12, 'docs(web): explain favourites (#12)', { merge_commit_sha: second }),
    pull(13, 'chore(ci): tweak (#13)', { merge_commit_sha: second }),
  ];
  const files = {
    10: ['apps/web/src/favourites.tsx'],
    11: ['apps/web/src/app.tsx'],
    12: ['apps/web/README.md'],
    13: ['.github/workflows/ci.yml'],
  };
  return {
    calls, releases,
    api: {
      closedPulls: () => pulls('a'.repeat(40), 'b'.repeat(40)),
      pullFiles: number => files[number],
      release: tag => publishedRelease(releases[tag] ? [{ ...releases[tag], tag_name: tag }] : [], tag),
      releaseById: id => Object.entries(releases)
        .map(([tag, release]) => ({ ...release, tag_name: tag }))
        .find(release => release.id === id),
      releaseFor: tag => releases[tag] || null,
      tagNames: () => [],
      editRelease: (id, body) => calls.edits.push({ id, body }),
      releaseRecord: () => asset,
      upload: (tag, bytes) => { asset = bytes; calls.uploads.push({ tag, bytes }); },
      attestations: () => [attestation({ commit }), mainAttestation({ commit })],
      run: () => releaseRun(commit),
      runJobs: passedRun,
      createTag: (tag, commit) => calls.tags.push({ tag, commit }),
      createDraftRelease: (draft) => {
        calls.drafts.push(draft);
        return { html_url: `${REPO_URL}/releases/tag/${draft.tag}` };
      },
      ...overrides,
    },
  };
}

function recordFor(repo, commit, extra = {}, name = 'component-release.json') {
  const path = join(repo.root, name);
  writeFileSync(path, JSON.stringify({
    component: 'web', version: 'v0.0.2', commit, image: 'ghcr.io/example/customer-web', digest: DIGEST, ...extra,
  }));
  return path;
}

test('the changes command reads the tags and pull requests of a clone', (t) => {
  const repo = clone(t);
  const { api } = fakeApi({ closedPulls: () => [
    pull(10, 'feat(web): add favourites (#10)', { merge_commit_sha: repo.second }),
    pull(11, 'fix(web): stop crash (#11)', { merge_commit_sha: repo.first }),
    pull(12, 'docs(web): explain favourites (#12)', { merge_commit_sha: repo.second }),
    pull(13, 'chore(ci): tweak (#13)', { merge_commit_sha: repo.second }),
  ] });
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work, api };
  const text = changes({ ...context, options: {} });
  assert.match(text, new RegExp(`^<!-- release-notes:changes -->\\nThe tag points at \`${repo.second.slice(0, 7)}\` on \`main\`, committed on \\d{4}-\\d{2}-\\d{2}\\. `
    + '1 pull request changed this component since \\[web/v0\\.0\\.1\\.\\.\\.web/v0\\.0\\.2\\]'));
  assert.ok(text.includes(`\n### Added\n- add favourites ([#10](${REPO_URL}/pull/10))\n`));
  assert.doesNotMatch(text, /stop crash|explain favourites|tweak/);
  const first = changes({ ...context, tag: 'web/v0.0.1', version: 'v0.0.1', options: {} });
  assert.match(first, /First tagged release of this component\. See the \[commits up to web\/v0\.0\.1\]/);
  assert.match(first, new RegExp(`at \`${repo.first.slice(0, 7)}\``));
  assert.throws(() => changes({ ...context, options: { base: 'event-service/v0.0.1' } }), /same component/);
  assert.throws(() => changes({ ...context, tag: 'web/v0.0.1', version: 'v0.0.1', options: { base: 'web/v0.0.2' } }),
    /base tag must be an ancestor/);
  const explicit = changes({ ...context, options: { base: 'web/v0.0.1' } });
  assert.match(explicit, /since \[web\/v0\.0\.1\.\.\.web\/v0\.0\.2\]/);
  assert.ok(explicit.includes(`\n### Added\n- add favourites ([#10](${REPO_URL}/pull/10))\n`));
});

test('draft refuses a commit that is not on main', (t) => {
  const repo = clone(t);
  const { api, calls } = fakeApi();
  const options = { sha: repo.third };
  assert.throws(() => draft({ repo: REPO, component: 'web', version: 'v0.0.3', tag: 'web/v0.0.3', options, cwd: repo.work, api }),
    /The release commit must be on main\./);
  assert.deepEqual(calls.tags, []);
  assert.deepEqual(calls.drafts, []);
});

test('a version bump cannot draft an older or divergent source, even with a stale local tag', (t) => {
  const repo = clone(t);
  const { api, calls } = fakeApi({ closedPulls: () => [pull(10, 'feat(web): tagged change', { merge_commit_sha: repo.second })] });
  const git = (...args) => execFileSync('git', args, { cwd: repo.work, encoding: 'utf8' }).trim();
  const attempt = (sha, preview) => draft({ repo: REPO, component: 'web', version: 'v0.0.4', tag: 'web/v0.0.4',
    options: { sha, 'dry-run': preview }, cwd: repo.work, api });
  repo.annotate('web/v0.0.3', repo.second);
  git('tag', '-f', 'web/v0.0.3', repo.first);
  for (const preview of [false, true]) {
    assert.throws(() => attempt(repo.first, preview), /at or after web\/v0\.0\.3/);
  }
  // The change list also starts at the origin commit, not the older local ref.
  assert.match(attempt(repo.second, true), /No pull request changed this component/);
  // Another component whose last tag is on the first commit can advance normally.
  assert.match(draft({ repo: REPO, component: 'event-service', tag: 'event-service/v0.0.2', version: 'v0.0.2',
    options: { sha: repo.second, 'dry-run': true }, cwd: repo.work, api }), /Would create event-service/);
  // A sibling of the proposed main commit is not its ancestor either.
  const sibling = git('commit-tree', `${repo.first}^{tree}`, '-p', repo.first, '-m', 'Separate release history');
  repo.annotate('web/v0.0.4', sibling);
  assert.throws(() => draft({ repo: REPO, component: 'web', tag: 'web/v0.0.5', version: 'v0.0.5',
    options: { sha: repo.second }, cwd: repo.work, api }), /at or after web\/v0\.0\.4/);
  assert.deepEqual(calls.tags, []);
  assert.deepEqual(calls.drafts, []);
});

test('a draft is created only for a version that advances from the latest tag', (t) => {
  const repo = clone(t);
  const { api, calls } = fakeApi();
  const draftFor = (tag, version, options) => draft({ repo: REPO, component: 'web', version, tag, options, cwd: repo.work, api });
  const preview = draftFor('web/v0.0.3', 'v0.0.3', { sha: repo.second, 'dry-run': true });
  assert.match(preview, new RegExp(`^Would create web/v0\\.0\\.3 at ${repo.second} and a draft release named "web v0\\.0\\.3" with:\\n\\n<!-- release-notes:changes -->`));
  assert.match(preview, /No pull request changed this component since \[web\/v0\.0\.2\.\.\.web\/v0\.0\.3\]/);
  assert.deepEqual(calls.tags, []);
  assert.deepEqual(calls.drafts, []);
  assert.throws(() => draftFor('web/v0.0.1', 'v0.0.1', { sha: repo.first, 'dry-run': true }), /must advance from web\/v0\.0\.2/);
  assert.throws(() => draftFor('web/v0.0.1', 'v0.0.1', { sha: repo.second, 'dry-run': true }), /web\/v0\.0\.1 already points at another commit/);
  assert.throws(() => draftFor('web/v0.0.3', 'v0.0.3', { sha: 'abc' }), /Pass --sha with the full commit/);
  assert.throws(() => draftFor('web/v0.0.3', 'v0.0.3', { sha: 'c'.repeat(40) }), /Fetch the commit first/);
  assert.throws(() => draftFor('web/v0.0.3', 'v0.0.3', {}), /Pass --sha with the full commit/);
  const created = draftFor('web/v0.0.3', 'v0.0.3', { sha: repo.second });
  assert.match(created, new RegExp(`^Draft release created: ${REPO_URL}/releases/tag/web/v0\\.0\\.3\\nReview the notes, then publish the release\\.`));
  assert.deepEqual(calls.tags, [{ tag: 'web/v0.0.3', commit: repo.second }]);
  assert.equal(calls.drafts.length, 1);
  assert.equal(calls.drafts[0].name, 'web v0.0.3');
  assert.match(calls.drafts[0].body, /^<!-- release-notes:changes -->/);
  // A tag that already has a release is refused before anything is written.
  for (const [existing, message] of [[{ draft: false }, /already has a published release/], [{ draft: true }, /already has a draft release/]]) {
    const taken = fakeApi({ releaseFor: () => existing });
    const options = { sha: repo.second };
    assert.throws(() => draft({ repo: REPO, component: 'web', version: 'v0.0.3', tag: 'web/v0.0.3', options, cwd: repo.work, api: taken.api }), message);
    assert.deepEqual(taken.calls.tags, []);
    assert.deepEqual(taken.calls.drafts, []);
  }
  // A tag that an earlier run created at the same commit is reused, so a second run finishes the draft.
  repo.annotate('web/v0.0.3', repo.second);
  const resumed = fakeApi();
  assert.match(draft({ repo: REPO, component: 'web', version: 'v0.0.3', tag: 'web/v0.0.3', options: { sha: repo.second }, cwd: repo.work, api: resumed.api }),
    /^Draft release created: /);
  assert.deepEqual(resumed.calls.tags, []);
  assert.equal(resumed.calls.drafts.length, 1);
  // The previous tag is read from origin, so a tag that exists only there still blocks an older version.
  execFileSync('git', ['push', '-q', 'origin', `${repo.second}:refs/tags/web/v0.0.4`], { cwd: repo.work, stdio: 'ignore' });
  assert.throws(() => draftFor('web/v0.0.3', 'v0.0.3', { sha: repo.second, 'dry-run': true }), /must advance from web\/v0\.0\.4/);
  execFileSync('git', ['fetch', '-q', 'origin', 'tag', 'web/v0.0.4'], { cwd: repo.work, stdio: 'ignore' });
  const firstTag = { repo: REPO, component: 'api-gateway', version: 'v0.0.1', tag: 'api-gateway/v0.0.1', options: { sha: repo.second, 'dry-run': true }, cwd: repo.work, api };
  assert.match(draft(firstTag), /Would create api-gateway\/v0\.0\.1 at [\s\S]*First tagged release of this component/);
  repo.annotate('web/v0.0.5', repo.first);
  assert.throws(() => draftFor('web/v0.0.5', 'v0.0.5', { sha: repo.first, 'dry-run': true }), /at or after web\/v0\.0\.4/);
  assert.throws(() => draftFor('web/v0.0.5', 'v0.0.5', { sha: repo.second, 'dry-run': true }), /already points at another commit/);
});

test('record bytes are paginated and fetched through the binary asset API', () => {
  const bytes = Buffer.from([0xc3, 0x28, 0x00]);
  const gh = fakeGh({
    [`repos/${REPO}/releases/7/assets#1`]: Array.from({ length: 100 }, (_, id) => ({ id, name: 'other' })),
    [`repos/${REPO}/releases/7/assets#2`]: [{ name: 'component-release.json', state: 'uploaded', id: 99 }],
    [`repos/${REPO}/releases/assets/99`]: () => bytes,
  });
  assert.equal(github(REPO, gh.client).releaseRecord(7), bytes);
  assert.deepEqual(gh.calls.at(-1), ['api', `repos/${REPO}/releases/assets/99`, '-H', 'Accept: application/octet-stream']);
});

test('document never edits the body after a conflicting, failed or unverifiable upload', (t) => {
  const repo = clone(t);
  const record = recordFor(repo, repo.second);
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work, options: { record, run: '1' } };
  const exact = readFileSync(record);
  for (const scenario of ['conflict', 'upload failure', 'missing after upload', 'wrong after upload']) {
    const { api, calls } = fakeApi({}, repo.second);
    let uploaded = false;
    api.releaseRecord = () => {
      if (scenario === 'conflict' || (uploaded && scenario === 'wrong after upload')) return Buffer.concat([exact, Buffer.from(' ')]);
      return null;
    };
    api.upload = () => {
      if (scenario === 'upload failure') throw new Error('upload failed');
      assert.notEqual(scenario, 'conflict');
      uploaded = true;
    };
    assert.throws(() => document({ ...context, api }), /upload failed|does not match/);
    assert.deepEqual(calls.edits, []);
  }

  const retry = fakeApi({ releaseRecord: () => exact, upload: () => assert.fail('must reuse existing asset') }, repo.second);
  document({ ...context, api: retry.api });
  assert.equal(retry.calls.edits.length, 1);
  retry.releases[context.tag].body = retry.calls.edits[0].body;
  assert.match(document({ ...context, api: retry.api }), /already current/);
  assert.equal(retry.calls.edits.length, 1);
});

test('document re-reads the exact release after asset verification and guards concurrent edits', (t) => {
  const repo = clone(t);
  const record = recordFor(repo, repo.second);
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work, options: { record, run: '1' } };
  const prose = 'Concurrent handwritten notes.';
  for (const change of [{ body: prose }, { draft: true }, { tag_name: 'web/v0.0.3' }, { id: 8 }]) {
    const { api, calls, releases } = fakeApi({}, repo.second);
    const upload = api.upload;
    let assetVerified = false;
    const releaseRecord = api.releaseRecord;
    api.releaseRecord = id => {
      const bytes = releaseRecord(id);
      assetVerified = !!bytes;
      return bytes;
    };
    api.upload = (tag, bytes) => {
      upload(tag, bytes);
      Object.assign(releases[tag], change);
    };
    const releaseById = api.releaseById;
    api.releaseById = id => {
      assert.equal(id, 7);
      assert.ok(assetVerified);
      const fresh = releaseById(id);
      return fresh && { ...fresh, ...change };
    };
    assert.throws(() => document({ ...context, api }), /Release changed .* body left unchanged/);
    assert.equal(calls.uploads.length, 1);
    assert.deepEqual(calls.edits, []);
  }
});

test('document reruns after an ambiguous committed upload without overwriting the asset', (t) => {
  const repo = clone(t);
  const record = recordFor(repo, repo.second);
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work, options: { record, run: '1' } };
  const { api, calls, releases } = fakeApi({}, repo.second);
  const upload = api.upload;
  api.upload = (tag, bytes) => {
    upload(tag, bytes);
    throw new Error('Connection lost after upload');
  };
  assert.throws(() => document({ ...context, api }), /Connection lost/);
  assert.equal(calls.uploads.length, 1);
  assert.deepEqual(calls.edits, []);
  releases[context.tag].body = 'Retry must preserve this newer prose.\n';
  api.upload = () => assert.fail('An identical stored asset must never be uploaded or overwritten');
  assert.match(document({ ...context, api }), /Release page updated/);
  assert.equal(calls.uploads.length, 1);
  assert.equal(calls.edits.length, 1);
  assert.match(calls.edits[0].body, /Retry must preserve this newer prose/);
});

test('the release page is updated only after a successful run with an attestation', (t) => {
  const repo = clone(t);
  const record = recordFor(repo, repo.second);
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work };
  const { api, calls } = fakeApi({}, repo.second);
  const preview = document({ ...context, options: { record, run: '1', 'with-changes': true, 'dry-run': true }, api });
  assert.ok(preview.startsWith('<!-- release-notes:changes -->\nThe tag points at'));
  assert.ok(preview.includes('\n\nNotes written by hand.\n\n<!-- release-notes:artifact -->\n### Published image\n\nPublished 2026-12-21 by release run [1]'));
  assert.deepEqual(calls.edits, []);

  const updated = document({ ...context, options: { record, run: '1', 'with-changes': true }, api });
  assert.equal(updated, `Release page updated: ${REPO_URL}/releases/tag/web/v0.0.2`);
  assert.deepEqual(calls.edits, [{ id: 7, body: preview }]);
  assert.deepEqual(calls.uploads, [{ tag: 'web/v0.0.2', bytes: readFileSync(record) }]);

  // A clone that lacks an earlier tag of the component must not report a first release.
  const staleClone = fakeApi({ tagNames: () => ['web/v0.0.1'] }, repo.second);
  execFileSync('git', ['tag', '-d', 'web/v0.0.1'], { cwd: repo.work, stdio: 'ignore' });
  assert.throws(() => document({ ...context, options: { record, run: '1', 'with-changes': true }, api: staleClone.api }),
    /This clone is missing web\/v0\.0\.1\. Run git fetch origin --tags first\./);
  assert.deepEqual(staleClone.calls.edits, []);
  // Without the change list the missing tag does not matter.
  assert.match(document({ ...context, options: { record, run: '1', 'dry-run': true }, api: staleClone.api }),
    /^Notes written by hand\.\n\n<!-- release-notes:artifact -->/);

  // Only the published release is edited, never a draft that carries the same tag.
  const draftOnly = fakeApi({}, repo.second);
  draftOnly.releases['web/v0.0.2'].draft = true;
  assert.throws(() => document({ ...context, options: { record, run: '1' }, api: draftOnly.api }), /No GitHub Release is published for web\/v0\.0\.2\./);
  assert.deepEqual(draftOnly.calls.edits, []);

  const stale = fakeApi({ release: tag => ({ ...fakeApi().releases[tag], body: 'Keep this.\n' + block('artifact', `old ${DIGEST}`) + '\nAnd this.' }) }, repo.second);
  const rewritten = document({ ...context, options: { record, run: '1', 'dry-run': true }, api: stale.api });
  // The expected image block comes from the first preview of the same record and run.
  const artifact = preview.slice(preview.indexOf('### Published image'), preview.lastIndexOf('\n<!-- /release-notes:artifact -->'));
  assert.equal(rewritten, 'Keep this.\n' + block('artifact', artifact) + '\nAnd this.');
  assert.doesNotMatch(rewritten, /old sha256/);
  assert.equal(rewritten.split('<!-- release-notes:artifact -->').length, 2);

  const bare = document({ ...context, options: { record, run: '1', rewrite: true, 'dry-run': true }, api });
  assert.ok(bare.startsWith('<!-- release-notes:artifact -->\n### Published image'));
  assert.doesNotMatch(bare, /Notes written by hand/);

  const failed = fakeApi({ runJobs: () => passedRun().map(item => (item.name === 'Publish and attest the verified component image' ? job(item.name, 'failure') : item)) }, repo.second);
  assert.throws(() => document({ ...context, options: { record, run: '1' }, api: failed.api }), /did not succeed at "Publish and attest/);
  assert.deepEqual(failed.calls.edits, []);
  const unattested = fakeApi({ attestations: () => [] }, repo.second);
  assert.throws(() => document({ ...context, options: { record, run: '1' }, api: unattested.api }), /No hosted attestation names/);
  assert.deepEqual(unattested.calls.edits, []);
  const foreignImage = fakeApi({ attestations: () => [attestation({ commit: repo.second, image: 'ghcr.io/example/customer-api-gateway' })] }, repo.second);
  assert.throws(() => document({ ...context, options: { record, run: '1' }, api: foreignImage.api }), /No hosted attestation names/);
  assert.deepEqual(foreignImage.calls.edits, []);
  for (const [body, message] of [
    ['<!-- release-notes:changes -->\nHand text.\n', /unclosed changes block/],
    [block('artifact', 'one') + '\n' + block('artifact', 'two'), /more than one artifact block/],
  ]) {
    const broken = fakeApi({ release: () => ({ ...fakeApi().releases['web/v0.0.2'], body }) }, repo.second);
    assert.throws(() => document({ ...context, options: { record, run: '1' }, api: broken.api }), message);
    assert.deepEqual(broken.calls.edits, []);
  }
  for (const changed of [{ event: 'workflow_dispatch' }, { head_branch: 'web/v0.0.3' }, { head_sha: repo.first }]) {
    const other = fakeApi({ run: () => releaseRun(repo.second, changed) }, repo.second);
    assert.throws(() => document({ ...context, options: { record, run: '1' }, api: other.api }), /is not the successful release run of web\/v0\.0\.2/);
    assert.deepEqual(other.calls.edits, []);
  }
  assert.throws(() => document({ ...context, options: { record: recordFor(repo, repo.first), run: '1', 'dry-run': true }, api }), /different source commit/);
  assert.throws(() => document({ ...context, options: { record: join(repo.root, 'missing.json'), run: '1' }, api }), /missing or is not valid JSON/);
  assert.throws(() => document({ ...context, options: { record, run: 'abc' }, api }), /numeric release run ID/);
  assert.throws(() => document({ ...context, options: { record }, api }), /Pass --record component-release\.json and --run RUN_ID/);
});

test('a missing, unreadable or mismatched record causes no page edit and no upload', (t) => {
  const repo = clone(t);
  const good = JSON.parse(readFileSync(recordFor(repo, repo.second), 'utf8'));
  const file = join(repo.root, 'bad-record.json');
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work };
  for (const [name, content, message] of [
    ['missing', null, /missing or is not valid JSON/],
    ['invalid JSON', '{', /missing or is not valid JSON/],
    ['component', { ...good, component: 'event-service' }, /different component or version/],
    ['version', { ...good, version: 'v0.0.1' }, /different component or version/],
    ['image', { ...good, image: 'ghcr.io/example/other-web' }, /unexpected image/],
    ['digest', { ...good, digest: 'sha256:abc' }, /invalid digest/],
    ['commit', { ...good, commit: repo.first }, /different source commit/],
  ]) {
    rmSync(file, { force: true });
    if (content !== null) writeFileSync(file, typeof content === 'string' ? content : JSON.stringify(content));
    const { api, calls } = fakeApi({}, repo.second);
    assert.throws(() => document({ ...context, options: { record: file, run: '1', 'with-changes': true }, api }), message, name);
    assert.deepEqual(calls, { edits: [], uploads: [], tags: [], drafts: [] }, name);
  }
});

test('document rejects malformed original markers before any write, even for a rewrite', (t) => {
  const repo = clone(t);
  const record = recordFor(repo, repo.second);
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work };
  const a = '<!-- release-notes:artifact -->', z = '<!-- /release-notes:artifact -->';
  const c = '<!-- release-notes:changes -->', x = '<!-- /release-notes:changes -->';
  for (const lines of [[z], [x, c, x], [a], [a, a, z], [a, a, z, z], [c, c, x, x], [a, c, x, z],
    [c, a, z, x], [a, c, z, x], [c, z], [a, z, z], [a, z, a, z], [c, x, c, x]]) {
    for (const rewrite of [false, true]) {
      const { api, calls, releases } = fakeApi({}, repo.second);
      releases[context.tag].body = lines.join('\r\n');
      assert.throws(() => document({ ...context, options: { record, run: '1', 'with-changes': true, rewrite }, api }),
        /release body/, lines.join(' '));
      assert.deepEqual(calls, { edits: [], uploads: [], tags: [], drafts: [] });
    }
  }
});

test('the first release edit and rerun preserve the original Markdown bytes', (t) => {
  const repo = clone(t);
  const record = recordFor(repo, repo.second);
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work };
  const examples = [
    ['    code sample\r\n\r\nLine with a hard break  ', '\n\n'],
    ['\t \r\n\r\n\r\n', ''],
    ['\n\nText  \n\n\n', ''],
    ['Preserve this line break  \r\n', '\n'],
  ];
  for (const [original, separator] of examples) {
    for (const withChanges of [false, true]) {
      const { api, calls, releases } = fakeApi({}, repo.second);
      const options = { record, run: '1', 'with-changes': withChanges };
      releases[context.tag].body = original;
      document({ ...context, options, api });
      const first = calls.edits[0].body;
      const from = withChanges ? first.indexOf('<!-- /release-notes:changes -->') + '<!-- /release-notes:changes -->\n\n'.length : 0;
      const to = first.indexOf('<!-- release-notes:artifact -->');
      assert.equal(first.slice(from, to), original + separator);
      releases[context.tag].body = first;
      document({ ...context, options, api });
      assert.deepEqual(calls.edits, [{ id: 7, body: first }]);
      assert.equal(calls.uploads.length, 1);
    }
  }
});

test('a second run keeps the one change list', (t) => {
  const repo = clone(t);
  const record = recordFor(repo, repo.second);
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work };
  const options = { record, run: '1', 'with-changes': true, 'dry-run': true };
  const merged = () => fakeApi({
    closedPulls: () => [pull(10, 'feat(web): add favourites (#10)', { merge_commit_sha: repo.second })],
  }, repo.second);
  const first = merged();
  const preview = document({ ...context, options, api: first.api });
  assert.match(preview, /1 pull request changed this component since \[web\/v0\.0\.1\.\.\.web\/v0\.0\.2\]/);
  assert.ok(preview.includes(`\n### Added\n- add favourites ([#10](${REPO_URL}/pull/10))\n`));
  // The draft already holds the change list, so the page is written back with it and documented again.
  const again = merged();
  again.releases['web/v0.0.2'].body = preview;
  assert.equal(document({ ...context, options, api: again.api }), preview);
});

test('a dry run reports every failure the real run reports', (t) => {
  const repo = clone(t);
  const record = recordFor(repo, repo.second);
  const context = { repo: REPO, component: 'web', version: 'v0.0.2', tag: 'web/v0.0.2', cwd: repo.work };
  const failedJob = fakeApi({ runJobs: () => [] }, repo.second);
  const wrongRun = fakeApi({ run: () => releaseRun(repo.second, { head_branch: 'web/v0.0.3' }) }, repo.second);
  for (const [api, file, message] of [
    [failedJob.api, record, /did not succeed at "Validate the component tag"/],
    [fakeApi({ attestations: () => [] }, repo.second).api, record, /No hosted attestation names/],
    [wrongRun.api, record, /is not the successful release run of web\/v0\.0\.2/],
    [fakeApi({}, repo.second).api, recordFor(repo, repo.first, {}, 'other-record.json'), /different source commit/],
  ]) {
    assert.throws(() => document({ ...context, options: { record: file, run: '1', 'dry-run': true }, api }), message);
    assert.throws(() => document({ ...context, options: { record: file, run: '1' }, api }), message);
  }
  assert.deepEqual(failedJob.calls.edits, []);
  assert.deepEqual(wrongRun.calls.edits, []);
  // A release without a published date is dated by its commit.
  const undated = fakeApi({}, repo.second);
  undated.releases['web/v0.0.2'].published_at = null;
  assert.match(document({ ...context, options: { record, run: '1', 'dry-run': true }, api: undated.api }),
    /Published \d{4}-\d{2}-\d{2} by release run \[1\]/);
});

test('the changelog groups each component with its newest tag first', (t) => {
  const repo = clone(t);
  const { api } = fakeApi({ closedPulls: () => [pull(10, 'feat(web): add favourites (#10)', { merge_commit_sha: repo.second })] });
  const text = changelog({ repo: REPO, cwd: repo.work, api });
  assert.ok(text.startsWith('# Changelog\n\nAll notable changes to each Customer Portal component are listed here. Each component has its own section, '
    + 'newest tag first, and each list starts at that component\'s first tag. A pull request that changed several components appears under each of them. '
    + 'The group names follow the release pages and the layout follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/). '
    + 'Tags have the form `component/vX.Y.Z`. Regenerate this file with `node scripts/release/refresh-changelog.mjs --write` after publishing a release. Verify without writing using `node scripts/release/refresh-changelog.mjs --check`.'));
  assert.match(text, /\n\n## event-service\n\n### \[event-service\/v0\.0\.1\]\(https:\/\/github\.com\/example\/customer\/commits\/event-service\/v0\.0\.1\) - \d{4}-\d{2}-\d{2}\n\nFirst tagged release of this component\./);
  assert.match(text, /\n\n## web\n\n### \[web\/v0\.0\.2\]\(https:\/\/github\.com\/example\/customer\/compare\/web\/v0\.0\.1\.\.\.web\/v0\.0\.2\) - 2026-12-21\n\n1 pull request changed this component since \[web\/v0\.0\.1\.\.\.web\/v0\.0\.2\]\([^)]*\)\.\n\n#### Added\n- add favourites \(\[#10\]\(https:\/\/github\.com\/example\/customer\/pull\/10\)\)\n\n### \[web\/v0\.0\.1\]\(https:\/\/github\.com\/example\/customer\/commits\/web\/v0\.0\.1\) - 2026-12-19\n\nFirst tagged release of this component\./);
  assert.equal(text.match(/^## /gm).length, 2);
  assert.equal(text.match(/^### /gm).length, 3);
  assert.ok(text.endsWith('.'));
  const undated = fakeApi({ release: tag => ({ ...fakeApi().releases[tag], published_at: null }) });
  assert.match(changelog({ repo: REPO, cwd: repo.work, api: undated.api }), /### \[web\/v0\.0\.2\]\([^)]*\) - \d{4}-\d{2}-\d{2}/);
  assert.doesNotMatch(changelog({ repo: REPO, cwd: repo.work, api: undated.api }), /1970-01-01/);
  // A clone that lacks a tag would drop entries, and any other release error must stop the regeneration.
  const staleClone = fakeApi({ tagNames: () => ['event-service/v0.0.2'] });
  assert.throws(() => changelog({ repo: REPO, cwd: repo.work, api: staleClone.api }), /This clone is missing event-service\/v0\.0\.2\. Run git fetch origin --tags first\./);
  const broken = fakeApi({ release: () => { throw new Error('gh api failed: HTTP 502'); } });
  assert.throws(() => changelog({ repo: REPO, cwd: repo.work, api: broken.api }), /HTTP 502/);
});

test('the command line rejects a missing or malformed tag before any request', (t) => {
  const scratch = mkdtempSync(join(tmpdir(), 'roomscanner-notes-cli-'));
  t.after(() => rmSync(scratch, { recursive: true, force: true }));
  const env = { ...process.env, GITHUB_REPOSITORY: REPO, GH_TOKEN: 'not-a-token', GITHUB_TOKEN: 'not-a-token' };
  const run = args => spawnSync(process.execPath, [SCRIPT, ...args], { cwd: scratch, encoding: 'utf8', env });
  for (const [args, message] of [
    [[], /Usage: node scripts\/release\/notes\.mjs <changes\|draft\|document\|changelog>/],
    [['publish', '--tag', 'web/v0.0.3'], /Usage: node scripts\/release\/notes\.mjs/],
    [['changes'], /Pass --tag component\/vX\.Y\.Z\./],
    [['changes', '--tag', 'v1.0.0'], /Expected a release tag of the form component\/vX\.Y\.Z/],
    [['changes', '--tag', 'web/v1.0.0-rc.1'], /Expected a release tag of the form component\/vX\.Y\.Z/],
    [['changes', '--tag'], /--tag needs a value\./],
    [['changes', '--tag', 'web/v1.0.0', '--force'], /Unknown option: --force/],
    [['document', '--tag', 'web/v0.0.2', '--record', 'x'], /Pass --record component-release\.json and --run RUN_ID\./],
    [['draft', '--tag', 'web/v0.0.3'], /Pass --sha with the full commit on main/],
  ]) {
    const result = run(args);
    assert.equal(result.status, 1, `${args.join(' ')} should fail`);
    assert.equal(result.stdout, '');
    assert.match(result.stderr, message);
  }
  const help = run(['--help']);
  assert.equal(help.status, 0, help.stderr);
  assert.equal(help.stderr, '');
  assert.equal(help.stdout, 'Usage: node scripts/release/notes.mjs <changes|draft|document|changelog> [--tag component/vX.Y.Z] [options]\n'
    + 'scripts/release/CONTEXT.md lists the steps and options.\n');
});

test('the changes command prints the notes of a first release from a clone', (t) => {
  const repo = clone(t);
  const env = { ...process.env, GITHUB_REPOSITORY: REPO, GH_TOKEN: 'not-a-token', GITHUB_TOKEN: 'not-a-token' };
  const result = spawnSync(process.execPath, [SCRIPT, 'changes', '--tag', 'web/v0.0.1'], { cwd: repo.work, encoding: 'utf8', env });
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, new RegExp(`^<!-- release-notes:changes -->\\nThe tag points at \`${repo.first.slice(0, 7)}\` on \`main\`, committed on \\d{4}-\\d{2}-\\d{2}\\. `
    + 'First tagged release of this component\\. See the \\[commits up to web/v0\\.0\\.1\\]\\(https://github\\.com/example/customer/commits/web/v0\\.0\\.1\\)\\.\\n<!-- /release-notes:changes -->\\n$'));
  assert.equal(result.stderr, '');
});
