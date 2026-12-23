import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

// One fixed branch: GitHub refuses a second open pull request from the same branch into main.
export const BRANCH = 'docs/changelog-refresh';
const FILE = 'CHANGELOG.md';
const MAX_BUFFER = 16 * 1024 * 1024;

const pullRequestBody = issue => `## Change

Refresh \`CHANGELOG.md\` from the published component tags. No other file changes.

## Task and requirements

Related #${issue}

## Verification and review

\`scripts/release/refresh-changelog-pr.mjs\` generated the file twice with the same result. Run \`node scripts/release/refresh-changelog.mjs --check\` on this branch to verify it. Independent review is still required.

## Browser and visual evidence

Not applicable. No user interface changes.

## Documentation and deployment

Documentation only. Nothing is deployed.

## Review notes

Generated file. Correct a wrong entry in its pull request title or tag, not by hand.
`;

function generateStable(generate) {
  const first = generate();
  if (!first.length || !first.equals(generate())) {
    throw new Error('Generation was empty or changed between runs. Nothing was pushed. Finish publishing and retry.');
  }
  return first;
}

/** Builds the commit in a temporary index, so the caller's checkout and staged work stay untouched. */
function commitChangelog(git, parent, content, issue) {
  const dir = mkdtempSync(join(tmpdir(), 'changelog-index-'));
  const env = { ...process.env, GIT_INDEX_FILE: join(dir, 'index') };
  try {
    const blob = git(['hash-object', '-w', '--stdin'], { input: content });
    git(['read-tree', parent], { env });
    git(['update-index', '--add', '--cacheinfo', `100644,${blob},${FILE}`], { env });
    const tree = git(['write-tree'], { env });
    return git(['commit-tree', tree, '-p', parent, '-m', `docs(release): refresh the component changelog (#${issue})`]);
  } finally { rmSync(dir, { recursive: true, force: true }); }
}

export function proposeRefresh({ cwd, issue, generate, gh }) {
  if (!/^[1-9]\d*$/.test(issue ?? '')) throw new Error('Pass the open issue number that owns this refresh.');
  const run = (args, options) => execFileSync('git', args, { cwd, maxBuffer: MAX_BUFFER, stdio: 'pipe', ...options });
  const git = (args, options) => run(args, options).toString().trim();
  const changelogAt = commit => run(['show', `${commit}:${FILE}`]);

  git(['fetch', '--quiet', '--tags', 'origin', '+refs/heads/main:refs/remotes/origin/main']);
  const content = generateStable(generate);
  if (content.equals(changelogAt('origin/main'))) return `${FILE} on main is current. No pull request is needed.`;

  const remoteTip = git(['ls-remote', 'origin', `refs/heads/${BRANCH}`]).split('\t')[0];
  if (remoteTip) git(['fetch', '--quiet', 'origin', remoteTip]);
  const open = JSON.parse(gh(['pr', 'list', '--head', BRANCH, '--base', 'main', '--state', 'open', '--json', 'url,isCrossRepository']))
    .find(pull => !pull.isCrossRepository);
  if (open && content.equals(changelogAt(remoteTip))) return `${open.url} is already up to date.`;

  const commit = commitChangelog(git, open ? remoteTip : 'origin/main', content, issue);
  try {
    git(['push', '--quiet', `--force-with-lease=refs/heads/${BRANCH}:${remoteTip}`, 'origin', `${commit}:refs/heads/${BRANCH}`]);
  } catch (error) {
    throw new Error(`The push to ${BRANCH} was refused. Another refresh may have finished first, so run this again.\n${error.stderr ?? ''}`);
  }
  if (open) return `Updated ${open.url}. Request a fresh review.`;
  const url = gh(['pr', 'create', '--head', BRANCH, '--base', 'main', '--title',
    `docs(release): refresh the component changelog (#${issue})`, '--body-file', '-'], pullRequestBody(issue)).trim();
  return `Opened ${url}. Link it on issue #${issue}, request a review and set its board fields.`;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  try {
    const [option, issue, extra] = process.argv.slice(2);
    if (option !== '--issue' || extra) throw new Error('Usage: node scripts/release/refresh-changelog-pr.mjs --issue NUMBER');
    const cwd = fileURLToPath(new URL('../../', import.meta.url));
    const notes = fileURLToPath(new URL('notes.mjs', import.meta.url));
    const options = { cwd, maxBuffer: MAX_BUFFER };
    console.log(proposeRefresh({
      cwd,
      issue,
      generate: () => execFileSync(process.execPath, [notes, 'changelog'], { ...options, stdio: ['ignore', 'pipe', 'inherit'] }),
      gh: (args, input) => execFileSync('gh', args, { ...options, input, encoding: 'utf8', stdio: ['pipe', 'pipe', 'inherit'] }),
    }));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
