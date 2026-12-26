import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { javaModules } from '../ci/plan.mjs';
import { affectsRelease, parseReleaseTag, versionAdvances } from './plan.mjs';

const sha = /^[0-9a-f]{40}$/;
const digest = /^sha256:[0-9a-f]{64}$/;
const conventional = /^([a-z]+)(?:\(([^)]*)\))?(!)?:\s+(\S.*)$/;
const internal = new Set(['build', 'chore', 'ci', 'docs', 'refactor', 'style', 'test']);
const sections = ['Breaking changes', 'Added', 'Changed', 'Dependencies', 'Fixed', 'Removed', 'Deprecated', 'Security', 'Other changes', 'Internal'];
export const requiredJobs = [
  'Validate the component tag',
  'Publish and attest the verified component image',
];
const commands = ['changes', 'draft', 'document', 'changelog'];
const RELEASE_WORKFLOW = '.github/workflows/release.yml';
const MAIN_WORKFLOW = '.github/workflows/main-validation.yml';
// Images from before main published any. verify-image.sh explains why nothing else is exempt.
const builtByRelease = new Set(readFileSync(new URL('built-by-release.txt', import.meta.url), 'utf8').split(/\r?\n/));
const flags = ['dry-run', 'rewrite', 'with-changes'];
const valued = ['tag', 'base', 'sha', 'record', 'run'];
const components = [...javaModules.map(unit => unit.name), 'web'];
const open = name => `<!-- release-notes:${name} -->`;
const close = name => `<!-- /release-notes:${name} -->`;
const day = value => new Date(value).toISOString().slice(0, 10);
const versionOf = (component, tag) => tag.slice(component.length + 1);
const newestFirst = component => (a, b) => (versionAdvances(versionOf(component, b), versionOf(component, a)) ? -1 : 1);

const invisible = /[\u00AD\u034F\u061C\u180E\u200B-\u200F\u202A-\u202E\u2060-\u206F\u{E0000}-\u{E007F}\uFEFF]/gu;
const markup = /[\\[*_`~[\]]/g;
const mention = /(^| )@/g;

/**
 * One visible line that cannot open a link, an HTML tag, a marker or a mention. Apply it once:
 * a second pass would escape the backslashes that this pass adds.
 */
export function clean(text) {
  return String(text ?? '')
    .replace(invisible, '')
    .replace(/</g, '&lt;')
    .replace(markup, match => `\\${match}`)
    .replace(/\s+/g, ' ')
    .replace(mention, '$1\\@')
    .trim();
}

export function sectionFor(pull) {
  const labels = new Set((pull.labels || []).map(label => (typeof label === 'string' ? label : label.name)));
  const author = pull.user?.login || '';
  const match = conventional.exec(clean(pull.title));
  const [type, scope] = [match?.[1] || '', match?.[2] || ''];
  if (labels.has('breaking-change') || match?.[3] || /\bBREAKING[ -]CHANGE:/.test(pull.body || '')) return 'Breaking changes';
  if (labels.has('security') || type === 'security' || /(?:^|\/)security$/.test(scope)) return 'Security';
  if (/(?:^|\/)deps$|dependencies/.test(scope) || /^dependabot/.test(author)) return 'Dependencies';
  if (!match) return 'Other changes';
  if (type === 'feat') return 'Added';
  if (type === 'fix') return 'Fixed';
  if (type === 'perf') return 'Changed';
  if (type === 'revert') return 'Removed';
  if (type === 'deprecate') return 'Deprecated';
  if (internal.has(type)) return 'Internal';
  return 'Other changes';
}

/**
 * The title without its type and scope. Its own number is dropped only at the very end, where a squash
 * merge repeats it. Any other number there is a reference and stays.
 */
function subject(text, number) {
  const found = conventional.exec(text)?.[4] ?? text;
  return found.replace(new RegExp(`\\s*\\(#${number}\\)$`), '') || found;
}

export function groupChanges(pulls) {
  const grouped = new Map();
  for (const pull of [...pulls].sort((a, b) => a.number - b.number)) {
    const text = clean(pull.title);
    const name = sectionFor(pull);
    if (!grouped.has(name)) grouped.set(name, []);
    grouped.get(name).push({ number: pull.number, text: subject(text, pull.number) });
  }
  return sections.filter(name => grouped.has(name)).map(name => [name, grouped.get(name)]);
}

export function selectPulls(pulls, commits, component, filesOf) {
  return pulls.filter(pull => commits.has(pull.merge_commit_sha))
    .filter(pull => affectsRelease(component, filesOf(pull.number)))
    .sort((a, b) => a.number - b.number);
}

const isReleaseTag = (tag, component) => {
  try {
    return parseReleaseTag(tag).component === component;
  } catch {
    return false;
  }
};

/** The highest well-formed tag of the component that is lower than VERSION, or an empty string. */
export function previousTag(component, version, tags) {
  return tags.filter(tag => isReleaseTag(tag, component) && versionAdvances(versionOf(component, tag), version))
    .sort(newestFirst(component))[0] || '';
}

export function block(name, content) {
  return `${open(name)}\n${content.trim()}\n${close(name)}`;
}

/**
 * A marker counts only when it is alone on its line. Trailing spaces are tolerated, because the page does not
 * display them and a marker that went unseen would leave its stale block on the page.
 */
function marker(text) {
  return new RegExp(`^${text}[ \\t]*\\r?$`, 'm');
}

function blockRanges(body) {
  const ranges = new Map();
  let active;
  // Leave the closing line's original newline (including CRLF) outside the replaced range.
  const tokens = /^<!-- (\/?)release-notes:(changes|artifact) -->[ \t]*(?=\r?$)/gm;
  for (const token of body.matchAll(tokens)) {
    const [, closing, name] = token;
    if (!closing) {
      if (active) throw new Error(`The release body has a nested ${name} marker inside the ${active.name} block.`);
      if (ranges.has(name)) throw new Error(`The release body has more than one ${name} block.`);
      active = { name, from: token.index };
    } else {
      if (!active || active.name !== name) throw new Error(`The release body has an unexpected closing ${name} marker.`);
      ranges.set(name, { from: active.from, to: token.index + token[0].length });
      active = undefined;
    }
  }
  if (active) throw new Error(`The release body has an unclosed ${active.name} block.`);
  return ranges;
}

export function hasBlock(body, name) {
  return marker(open(name)).test(body);
}

/** An unclosed marker would hide everything after it on the page, so refuse to write such a body. */
export function checkMarkers(body) {
  blockRanges(body);
  return body;
}

/** Replace a marked block in place, or append it. Text outside the block is left alone. */
export function mergeBlock(body, name, content) {
  const found = blockRanges(body).get(name);
  if (!found) {
    const separator = !body || /(?:\r?\n){2}$/.test(body) ? '' : body.endsWith('\n') ? '\n' : '\n\n';
    return body + separator + block(name, content) + '\n';
  }
  return body.slice(0, found.from) + block(name, content) + body.slice(found.to);
}

function renderSections(pulls, url, depth = 3) {
  const lines = [];
  for (const [name, entries] of groupChanges(pulls)) {
    if (name === 'Internal') {
      lines.push('', `Internal changes (build, chore, CI, docs, refactor, style, test): ${entries.map(entry => `#${entry.number}`).join(', ')}.`);
      continue;
    }
    lines.push('', `${'#'.repeat(depth)} ${name}`);
    for (const entry of entries) lines.push(`- ${entry.text} ([#${entry.number}](${url}/pull/${entry.number}))`);
  }
  return lines;
}

function describe({ repository, tag, base, pulls }) {
  const url = `https://github.com/${repository}`;
  if (!base) return `First tagged release of this component. See the [commits up to ${tag}](${url}/commits/${tag}).`;
  const range = `[${base}...${tag}](${url}/compare/${base}...${tag})`;
  const count = `${pulls.length} pull request${pulls.length === 1 ? '' : 's'}`;
  return pulls.length ? `${count} changed this component since ${range}.` : `No pull request changed this component since ${range}.`;
}

export function renderChanges({ repository, tag, base, commit, date, pulls }) {
  const url = `https://github.com/${repository}`;
  const full = base ? ['', `Full changelog: [${base}...${tag}](${url}/compare/${base}...${tag})`] : [];
  return block('changes', [
    `The tag points at \`${commit.slice(0, 7)}\` on \`main\`, committed on ${date}. ${describe({ repository, tag, base, pulls })}`,
    ...renderSections(pulls, url),
    ...full,
  ].join('\n'));
}

export function validateRecord(record, { component, version, repository, commit }) {
  if (record?.component !== component || record?.version !== version) {
    throw new Error('The release record names a different component or version.');
  }
  if (record?.image !== `ghcr.io/${repository.toLowerCase()}-${component}`) throw new Error('The release record names an unexpected image.');
  if (!digest.test(record?.digest || '')) throw new Error('The release record has an invalid digest.');
  if (!sha.test(record?.commit || '') || record.commit !== commit) throw new Error('The release record names a different source commit.');
}

/**
 * Every required job must have run and succeeded. A matrix job may skip instances, but at least one must
 * run, and every instance that ran must have succeeded.
 */
export function verifyRun(jobs) {
  for (const name of requiredJobs) {
    const ran = jobs.filter(job => job.name.split(' / ').includes(name) && job.conclusion !== 'skipped');
    if (!ran.length || ran.some(job => job.conclusion !== 'success')) {
      throw new Error(`The release run did not succeed at "${name}". Document the release only after a successful run.`);
    }
  }
}

/** The documented run must be the successful release run of this exact tag and commit. */
export function verifyReleaseRun(run, { repository, tag, commit }) {
  const same = run?.event === 'release' && run.path === RELEASE_WORKFLOW && run.status === 'completed'
    && run.conclusion === 'success' && run.head_branch === tag && run.head_sha === commit
    && run.repository?.full_name?.toLowerCase() === repository.toLowerCase();
  if (!same) throw new Error(`The run is not the successful release run of ${tag} at ${commit}.`);
}

/**
 * One stored attestation must name this image and digest, come from the release workflow at this tag,
 * build this commit and belong to this run. Another one must come from main validation of the same commit,
 * because a release only promotes the image that main built. The bundles are read from GitHub's attestation
 * store for this repository. The deployment gate performs the full signature check.
 */
export function verifyAttestation(attestations, { repository, image, digest, tag, commit, run }) {
  const url = `https://github.com/${repository}`.toLowerCase();
  const attested = (path, ref, invocationPrefix) => (attestations || []).some(attestation => {
    let statement;
    try {
      statement = JSON.parse(Buffer.from(attestation.bundle?.dsseEnvelope?.payload || '', 'base64').toString('utf8'));
    } catch {
      return false;
    }
    const definition = statement.predicate?.buildDefinition || {};
    const workflow = definition.externalParameters?.workflow || {};
    const source = definition.resolvedDependencies?.[0]?.digest || {};
    const invocation = String(statement.predicate?.runDetails?.metadata?.invocationId || '').toLowerCase();
    return (statement.subject || []).some(subject => subject.name === image
        && subject.digest?.sha256 === digest.slice('sha256:'.length))
      && String(workflow.repository || '').toLowerCase() === url && workflow.path === path
      && workflow.ref === ref && source.gitCommit === commit && invocation.startsWith(invocationPrefix);
  });
  if (!attested(RELEASE_WORKFLOW, `refs/tags/${tag}`, `${url}/actions/runs/${run}/attempts/`)) {
    throw new Error(`No hosted attestation names ${image} at ${digest} for ${tag}, commit ${commit} and run ${run}.`);
  }
  if (!builtByRelease.has(`${tag} ${digest}`) && !attested(MAIN_WORKFLOW, 'refs/heads/main', `${url}/actions/runs/`)) {
    throw new Error(`Main validation never published ${image} at ${digest}, so ${tag} is not a usable release.`);
  }
  return true;
}

/** The published image section. mergeBlock adds the markers that let a later run replace it. */
export function renderArtifact({ repository, commit, record, run, published, tag }) {
  const url = `https://github.com/${repository}`;
  const runLink = `[${run}](${url}/actions/runs/${run})`;
  const rows = [
    ['Image', `\`${record.image}\``],
    ['Digest', `\`${record.digest}\``],
    ['Source commit', `\`${commit}\``],
    ['Release run', runLink],
    ['Image scan', `The scan passed in ${runLink}. It fails only on a critical finding with a fix available`],
    ['Attestation', `Present in GitHub's attestation store for this digest. It names the release workflow, ${tag} and this commit. The deployment gate checks its signature`],
  ];
  return [
    '### Published image',
    '',
    `Published ${published} by release run ${runLink}, whose tag check, image scan, publish and attestation all succeeded. `
    + 'Record rollout and rollback evidence on the task that owns the deployment.',
    '',
    '| | |',
    '|---|---|',
    ...rows.map(([name, value]) => `| ${name} | ${value} |`),
    '',
    '`component-release.json` from that run is attached to this release. Deploy only through the gate in the '
    + `[release runbook](${url}/blob/${commit}/scripts/release/CONTEXT.md). The gate checks the image signature, the signing workflow and this commit.`,
  ].join('\n');
}

/** The published release of TAG. A draft does not count: it has no published date, and a page edit must reach the published release. */
export function publishedRelease(releases, tag) {
  const found = releases.filter(item => item.tag_name === tag && !item.draft);
  if (!found.length) throw new Error(`No GitHub Release is published for ${tag}.`);
  return found[0];
}

function git(cwd, args, hint = '') {
  try {
    return execFileSync('git', args, { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 16 * 1024 * 1024 }).trim();
  } catch (error) {
    const detail = String(error.stderr || '').trim().slice(0, 200);
    throw new Error(`git ${args.join(' ')} failed.${detail ? ` ${detail}` : ''}${hint ? ` ${hint}` : ''}`);
  }
}

const pause = ms => Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms);

/**
 * Runs one gh command. A read is tried three times on a transient failure. A write is tried once, because a
 * repeated create call can leave two tags or two drafts behind.
 */
export function request(args, { exec = execFileSync, wait = pause, binary = false } = {}) {
  const reading = args[0] === 'api' && !args.includes('-X');
  for (let attempt = 0; ; attempt += 1) {
    try {
      return exec('gh', args, { encoding: binary ? 'buffer' : 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 64 * 1024 * 1024 });
    } catch (error) {
      const message = String(error.stderr || error.message).trim();
      if (/rate limit/i.test(message)) {
        throw new Error(`The GitHub API limit for this hour is used up. Run the command again after the reset time. ${message.slice(0, 200)}`);
      }
      if (!reading || attempt === 2 || !/timed out|connect|stream error|HTTP 5\d\d/i.test(message)) {
        throw new Error(`gh ${args.slice(0, 4).join(' ')} failed: ${message.slice(0, 300)}`);
      }
      wait(2000 * (attempt + 1));
    }
  }
}

/** The GitHub client. CALL runs each gh command, so a test can supply its own. */
export function github(repository, call = request) {
  const get = path => JSON.parse(call(['api', path]));
  const pages = (path, pick = rows => rows) => {
    const rows = [];
    for (let page = 1; ; page += 1) {
      const batch = pick(get(`${path}${path.includes('?') ? '&' : '?'}per_page=100&page=${page}`));
      rows.push(...batch);
      if (batch.length < 100) return rows;
    }
  };
  const withInput = (value, send) => {
    const dir = mkdtempSync(join(tmpdir(), 'release-notes-'));
    try {
      const file = join(dir, 'input.json');
      writeFileSync(file, value, { mode: 0o600 });
      return send(file);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  };
  let pulls;
  let releases;
  let tagNames;
  const files = new Map();
  const allReleases = () => (releases ??= pages(`repos/${repository}/releases`));
  return {
    closedPulls() {
      pulls ??= pages(`repos/${repository}/pulls?state=closed&sort=created&direction=desc`);
      return pulls;
    },
    pullFiles(number) {
      // GitHub lists at most 300 files per pull request, so a larger one is judged by those files alone.
      if (!files.has(number)) {
        files.set(number, pages(`repos/${repository}/pulls/${number}/files`).map(file => file.filename));
      }
      return files.get(number);
    },
    release: tag => publishedRelease(allReleases(), tag),
    releaseById: id => get(`repos/${repository}/releases/${id}`),
    releaseFor: tag => allReleases().find(item => item.tag_name === tag) || null,
    tagNames() {
      tagNames ??= pages(`repos/${repository}/tags`, page => page.map(tag => tag.name));
      return tagNames;
    },
    editRelease(id, body) {
      withInput(JSON.stringify({ body }), file => call(['api', '-X', 'PATCH', `repos/${repository}/releases/${id}`, '--input', file]));
    },
    releaseRecord(id) {
      const matches = pages(`repos/${repository}/releases/${id}/assets`)
        .filter(asset => asset.name === 'component-release.json');
      if (!matches.length) return null;
      if (matches.length !== 1 || matches[0].state !== 'uploaded' || !Number.isSafeInteger(matches[0].id) || matches[0].id < 1) {
        throw new Error('The existing component-release.json asset is not uniquely downloadable.');
      }
      return call(['api', `repos/${repository}/releases/assets/${matches[0].id}`, '-H', 'Accept: application/octet-stream'], { binary: true });
    },
    upload(tag, bytes) {
      const dir = mkdtempSync(join(tmpdir(), 'release-record-'));
      try {
        const file = join(dir, 'component-release.json');
        writeFileSync(file, bytes, { mode: 0o600 });
        call(['release', 'upload', tag, file, '-R', repository]);
      } finally {
        rmSync(dir, { recursive: true, force: true });
      }
    },
    attestations(value) {
      try {
        return get(`repos/${repository}/attestations/${value}`).attestations;
      } catch (error) {
        if (/HTTP 404/.test(error.message)) return [];
        throw error;
      }
    },
    run: id => get(`repos/${repository}/actions/runs/${id}`),
    runJobs: run => pages(`repos/${repository}/actions/runs/${run}/jobs`, page => page.jobs),
    createTag(tag, commit) {
      call(['api', '-X', 'POST', `repos/${repository}/git/refs`, '-f', `ref=refs/tags/${tag}`, '-f', `sha=${commit}`]);
    },
    createDraftRelease({ tag, name, body }) {
      return JSON.parse(withInput(JSON.stringify({ tag_name: tag, name, body, draft: true }),
        file => call(['api', '-X', 'POST', `repos/${repository}/releases`, '--input', file])));
    },
  };
}

const lines = text => text.split('\n').filter(Boolean);

/** Tags of the component in the local clone that follow the release tag form. Any other tag is ignored. */
function localTags(component, cwd) {
  return lines(git(cwd, ['for-each-ref', '--format=%(refname:short)', `refs/tags/${component}/*`]))
    .filter(tag => isReleaseTag(tag, component));
}

/**
 * A clone that lacks a tag would make a page say "first tagged release" or make the changelog skip entries,
 * so refuse to continue when GitHub holds a tag of the component that the clone does not.
 */
function missingTags(component, cwd, api) {
  const local = new Set(localTags(component, cwd));
  return api.tagNames().filter(tag => isReleaseTag(tag, component) && !local.has(tag));
}

/**
 * The same, read from origin. Used before a tag is created, and by `changes`, which has to answer for a
 * clone that may not hold every tag yet.
 */
function remoteTagCommits(component, cwd) {
  const tags = new Map();
  const refs = lines(git(cwd, ['ls-remote', '--tags', 'origin', `refs/tags/${component}/*`]));
  for (const line of refs) {
    const [object, ref] = line.split('\t');
    const peeled = ref.endsWith('^{}');
    const tag = ref.slice('refs/tags/'.length, peeled ? -3 : undefined);
    if (isReleaseTag(tag, component) && (peeled || !tags.has(tag))) tags.set(tag, object);
  }
  return tags;
}

function taggedCommit(cwd, ref) {
  return git(cwd, ['rev-parse', '--verify', '--quiet', `${ref}^{commit}`], 'Run git fetch origin --tags first.');
}

function dateOf(cwd, commit) {
  return day(git(cwd, ['log', '-1', '--format=%cI', commit]));
}

function collectChanges({ component, from, to, cwd, api }) {
  if (!from) return [];
  const commits = new Set(git(cwd, ['rev-list', '--first-parent', `${from}..${to}`]).split('\n').filter(Boolean));
  return selectPulls(api.closedPulls(), commits, component, api.pullFiles);
}

function changesText({ repo, component, tag, base, baseCommit, commit, cwd, api }) {
  const pulls = collectChanges({ component, from: baseCommit ?? (base ? taggedCommit(cwd, base) : ''), to: commit, cwd, api });
  return renderChanges({ repository: repo, tag, base, commit, date: dateOf(cwd, commit), pulls });
}

export function changes({ repo, component, version, tag, options = {}, cwd, api }) {
  const tags = [...remoteTagCommits(component, cwd).keys()];
  const base = options.base || previousTag(component, version, tags);
  if (options.base) {
    if (parseReleaseTag(options.base).component !== component) throw new Error('The base tag must belong to the same component.');
    git(cwd, ['merge-base', '--is-ancestor', options.base, tag], 'The base tag must be an ancestor of the release tag.');
  }
  return changesText({ repo, component, tag, base, commit: taggedCommit(cwd, tag), cwd, api });
}

export function draft({ repo, component, version, tag, options = {}, cwd, api }) {
  const commit = options.sha || '';
  if (!sha.test(commit)) throw new Error('Pass --sha with the full commit on main that the tag will point to.');
  git(cwd, ['cat-file', '-e', `${commit}^{commit}`], 'Fetch the commit first.');
  git(cwd, ['merge-base', '--is-ancestor', commit, 'origin/main'], 'The release commit must be on main.');
  const tags = remoteTagCommits(component, cwd);
  const remote = tags.get(tag);
  if (remote && remote !== commit) throw new Error(`${tag} already points at another commit.`);
  const base = [...tags.keys()].filter(other => other !== tag).sort(newestFirst(component))[0] || '';
  const baseCommit = tags.get(base);
  if (base) {
    if (!versionAdvances(versionOf(component, base), version)) throw new Error(`The version must advance from ${base}.`);
    git(cwd, ['cat-file', '-e', `${baseCommit}^{commit}`], `Fetch the source of ${base} from origin first.`);
    git(cwd, ['merge-base', '--is-ancestor', baseCommit, commit], `The release commit must be at or after ${base} on the same history.`);
  }
  const name = `${component} ${version}`;
  const existing = api.releaseFor(tag);
  if (existing) throw new Error(`${tag} already has ${existing.draft ? 'a draft release' : 'a published release'}. Edit that release instead of creating another.`);
  const body = changesText({ repo, component, tag, base, baseCommit, commit, cwd, api });
  if (options['dry-run']) return `Would create ${tag} at ${commit} and a draft release named "${name}" with:\n\n${body}`;
  if (!remote) api.createTag(tag, commit);
  const release = api.createDraftRelease({ tag, name, body });
  return `Draft release created: ${release.html_url}\nReview the notes, then publish the release. `
    + 'The release page workflow adds the published image to the page.';
}

export function document({ repo, component, version, tag, options = {}, cwd, api }) {
  if (!options.record || !options.run) throw new Error('Pass --record component-release.json and --run RUN_ID.');
  if (!/^\d+$/.test(options.run)) throw new Error('--run must be the numeric release run ID.');
  let record;
  let bytes;
  try {
    bytes = readFileSync(options.record);
    record = JSON.parse(bytes.toString('utf8'));
  } catch {
    throw new Error(`The release record at ${options.record} is missing or is not valid JSON.`);
  }
  const commit = taggedCommit(cwd, tag);
  validateRecord(record, { component, version, repository: repo, commit });
  verifyReleaseRun(api.run(options.run), { repository: repo, tag, commit });
  verifyRun(api.runJobs(options.run));
  verifyAttestation(api.attestations(record.digest), {
    repository: repo, image: record.image, digest: record.digest, tag, commit, run: options.run,
  });
  const release = api.release(tag);
  const original = checkMarkers(release.body || '');
  let body = options.rewrite ? '' : original;
  if (options['with-changes'] && !hasBlock(body, 'changes')) {
    const missing = missingTags(component, cwd, api);
    if (missing.length) throw new Error(`This clone is missing ${missing.join(', ')}. Run git fetch origin --tags first.`);
    const base = previousTag(component, version, localTags(component, cwd));
    body = `${changesText({ repo, component, tag, base, commit, cwd, api })}\n\n${body}`;
  }
  body = checkMarkers(mergeBlock(body, 'artifact', renderArtifact({
    repository: repo, commit, record, run: options.run,
    published: release.published_at ? day(release.published_at) : dateOf(cwd, commit), tag,
  })));
  if (options['dry-run']) return body;
  let existing = api.releaseRecord(release.id);
  if (existing === null) {
    api.upload(tag, bytes);
    existing = api.releaseRecord(release.id);
  }
  if (!Buffer.isBuffer(existing) || !bytes.equals(existing)) {
    throw new Error('Published component-release.json does not match the verified input bytes; release page left unchanged.');
  }
  if (body !== original) {
    // Narrow the race with a fresh read; GitHub does not guarantee an atomic compare-and-swap
    // for release body edits. Exclude asset metadata, which the upload may have changed.
    const fresh = api.releaseById(release.id);
    const unchanged = ['id', 'tag_name', 'draft', 'prerelease', 'published_at', 'target_commitish', 'name', 'immutable', 'body']
      .every(field => fresh?.[field] === release[field]);
    if (!unchanged) {
      throw new Error('Release changed while the asset was verified; body left unchanged. Re-run to preserve the latest page.');
    }
    api.editRelease(release.id, body);
  }
  return body === original
    ? `Release page already current: ${release.html_url}`
    : `Release page updated: ${release.html_url}`;
}

export function changelog({ repo, cwd, api }) {
  const url = `https://github.com/${repo}`;
  const missing = components.flatMap(component => missingTags(component, cwd, api));
  if (missing.length) throw new Error(`This clone is missing ${missing.join(', ')}. Run git fetch origin --tags first.`);
  const out = [
    '# Changelog',
    '',
    'All notable changes to each Customer Portal component are listed here. Each component has its own section, '
    + 'newest tag first, and each list starts at that component\'s first tag. A pull request that changed several '
    + 'components appears under each of them. The group names follow the release pages and the layout follows '
    + '[Keep a Changelog](https://keepachangelog.com/en/1.1.0/). Tags have the form `component/vX.Y.Z`. '
    + 'Regenerate this file with `node scripts/release/refresh-changelog.mjs --write` after publishing a release. Verify without writing using `node scripts/release/refresh-changelog.mjs --check`.',
  ];
  for (const component of components) {
    const tags = localTags(component, cwd).sort(newestFirst(component));
    if (!tags.length) continue;
    out.push('', `## ${component}`);
    for (const [index, tag] of tags.entries()) {
      const commit = taggedCommit(cwd, tag);
      const earlier = tags[index + 1] || '';
      const pulls = collectChanges({ component, from: earlier ? taggedCommit(cwd, earlier) : '', to: tag, cwd, api });
      const link = earlier ? `${url}/compare/${earlier}...${tag}` : `${url}/commits/${tag}`;
      let published = dateOf(cwd, commit);
      try {
        const found = api.release(tag).published_at;
        if (found) published = day(found);
      } catch (error) {
        // A tag without a published release is dated by its commit. Any other failure must stop the regeneration.
        if (!/No GitHub Release is published/.test(error.message)) throw error;
      }
      out.push('', `### [${tag}](${link}) - ${published}`, '', describe({ repository: repo, tag, base: earlier, pulls }),
        ...renderSections(pulls, url, 4));
    }
  }
  return out.join('\n');
}

function parseArguments(argv) {
  const options = {};
  for (let index = 0; index < argv.length; index += 1) {
    const name = argv[index].replace(/^--/, '');
    if (flags.includes(name)) options[name] = true;
    else if (valued.includes(name)) {
      const value = argv[index + 1];
      if (value === undefined || value.startsWith('--')) throw new Error(`${argv[index]} needs a value.`);
      options[name] = value;
      index += 1;
    } else throw new Error(`Unknown option: ${argv[index]}`);
  }
  return options;
}

export function repository(cwd, env = process.env) {
  if (env.GITHUB_REPOSITORY) return env.GITHUB_REPOSITORY;
  const match = /github\.com[:/]([^/]+)\/([^/]+?)(?:\.git)?\/?$/i.exec(git(cwd, ['remote', 'get-url', 'origin']));
  if (!match) throw new Error('Could not read the GitHub repository from the origin remote.');
  return `${match[1]}/${match[2]}`;
}

function main(argv) {
  const [command, ...rest] = argv;
  const usage = `Usage: node scripts/release/notes.mjs <${commands.join('|')}> [--tag component/vX.Y.Z] [options]\n`
    + 'scripts/release/CONTEXT.md lists the steps and options.';
  if (command === '--help' || command === '-h') return usage;
  if (!commands.includes(command)) throw new Error(usage);
  const options = parseArguments(rest);
  if (command !== 'changelog' && !options.tag) throw new Error('Pass --tag component/vX.Y.Z.');
  const release = command === 'changelog' ? {} : parseReleaseTag(options.tag);
  const cwd = process.cwd();
  const repo = repository(cwd);
  const api = github(repo);
  if (command === 'changelog') return changelog({ repo, cwd, api });
  return { changes, draft, document }[command]({ repo, ...release, tag: options.tag, options, cwd, api });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const text = main(process.argv.slice(2));
    if (text) process.stdout.write(text.endsWith('\n') ? text : `${text}\n`);
  } catch (error) {
    console.error(`Release notes failed: ${error.message}`);
    process.exitCode = 1;
  }
}
