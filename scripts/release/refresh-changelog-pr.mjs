import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { repository } from './notes.mjs';

// One fixed branch: GitHub refuses a second open pull request from the same branch into main.
export const BRANCH = 'docs/changelog-refresh';
const FILE = 'CHANGELOG.md';
const GENERATOR = ['scripts/release/notes.mjs', 'scripts/release/plan.mjs', 'scripts/ci/plan.mjs'];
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

function requirePublished(content, gh) {
  const listed = [...content.toString().matchAll(/^### \[([^\]]+)\]/gm)].map(match => match[1]);
  const published = new Set(JSON.parse(gh(['release', 'list', '--limit', '1000', '--json', 'tagName,isDraft']))
    .filter(release => !release.isDraft).map(release => release.tagName));
  const unpublished = listed.filter(tag => !published.has(tag));
  if (unpublished.length) throw new Error(`No published release for ${unpublished.join(', ')}. Publish it or remove the stray local tag, then retry.`);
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

  const findOpen = () => JSON.parse(gh(['pr', 'list', '--head', BRANCH, '--base', 'main', '--state', 'open', '--json', 'url,isCrossRepository']))
    .find(pull => !pull.isCrossRepository);

  // Read the branch before generating, so the lease refuses any refresh pushed during this run.
  const remoteTip = git(['ls-remote', 'origin', `refs/heads/${BRANCH}`]).split('\t')[0];
  git(['fetch', '--quiet', '--tags', 'origin', '+refs/heads/main:refs/remotes/origin/main', ...(remoteTip ? [remoteTip] : [])]);
  const unrelated = remoteTip
    ? git(['diff', '--name-only', `origin/main...${remoteTip}`]).split('\n').filter(path => path && path !== FILE)
    : [];
  if (unrelated.length) {
    throw new Error(`${BRANCH} on origin has other changes (${unrelated.join(', ')}). Nothing was pushed. Move that work to another branch, then retry.`);
  }
  if (git(['diff', '--name-only', 'origin/main', '--', ...GENERATOR])) {
    throw new Error('The changelog generator differs from main in this checkout. Switch to current main and retry.');
  }
  const content = generateStable(generate);
  const open = findOpen();
  if (content.equals(changelogAt('origin/main'))) {
    return `${FILE} on main is current. No pull request is needed.${open ? ` Close ${open.url}, which is out of date.` : ''}`;
  }
  requirePublished(content, gh);
  if (open && !remoteTip) throw new Error(`${open.url} opened during this run. Nothing was pushed, so run this again.`);
  if (open && content.equals(changelogAt(remoteTip))) return `${open.url} is already up to date.`;

  const commit = commitChangelog(git, open ? remoteTip : 'origin/main', content, issue);
  try {
    git(['push', '--quiet', `--force-with-lease=refs/heads/${BRANCH}:${remoteTip}`, 'origin', `${commit}:refs/heads/${BRANCH}`]);
  } catch (error) {
    throw new Error(`The push to ${BRANCH} was refused. Another refresh may have finished first, so run this again.\n${error.stderr ?? ''}`);
  }
  if (open) {
    if (!findOpen()) throw new Error(`${open.url} was closed or merged during this run, so run this again.`);
    return `Updated ${open.url}. Request a fresh review.`;
  }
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
    const repo = repository(cwd);
    console.log(proposeRefresh({
      cwd,
      issue,
      generate: () => execFileSync(process.execPath, [notes, 'changelog'], { ...options, stdio: ['ignore', 'pipe', 'inherit'] }),
      gh: (args, input) => execFileSync('gh', [...args, '--repo', repo], { ...options, input, encoding: 'utf8', stdio: ['pipe', 'pipe', 'inherit'] }),
    }));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
