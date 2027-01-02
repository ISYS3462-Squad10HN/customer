import { appendFileSync, existsSync, readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

function attributes(tag) {
  return Object.fromEntries([...tag.matchAll(/([\w-]+)="([^"]*)"/g)].map(([, key, value]) => [key, value]));
}

export function parseJaCoCo(xml, source) {
  if (!/<report\b/.test(xml)) throw new Error('Invalid JaCoCo report');
  const report = new Map();
  // JaCoCo can emit a self-closing sourcefile for an interface or other
  // non-executable source. Match that element on its own rather than
  // borrowing the next sourcefile's closing tag and coverage lines.
  for (const [, packageTag, packageBody = ''] of xml.matchAll(/<package\b([^>]*?)(?:\/>|>([\s\S]*?)<\/package>)/g)) {
    for (const [, fileTag, fileBody = ''] of packageBody.matchAll(/<sourcefile\b([^>]*?)(?:\/>|>([\s\S]*?)<\/sourcefile>)/g)) {
      const lines = new Map();
      for (const entry of fileBody.matchAll(/<line\b([^>]*?)\/>/g)) {
        const { nr, mi, ci } = attributes(entry[1]);
        if (Number(mi) + Number(ci) > 0) lines.set(Number(nr), Number(ci) > 0);
      }
      report.set(path.posix.join(source, attributes(packageTag).name, attributes(fileTag).name), lines);
    }
  }
  return report;
}

export function parseLcov(contents, cwd) {
  const report = new Map();
  let lines;
  for (const row of contents.split(/\r?\n/)) {
    if (row.startsWith('SF:')) {
      const name = row.slice(3).replaceAll('\\', '/');
      const relative = path.isAbsolute(name) ? path.relative(cwd, name).replaceAll('\\', '/') : name.replace(/^\.\//, '');
      const repoName = relative.startsWith('apps/web/') ? relative : path.posix.join('apps/web', relative);
      lines = report.get(repoName) ?? new Map();
      report.set(repoName, lines);
    } else if (row === 'end_of_record') {
      lines = undefined;
    } else if (row.startsWith('DA:') && lines) {
      const [line, hit] = row.slice(3).split(',').map(Number);
      lines.set(line, hit > 0 || lines.get(line) === true);
    }
  }
  return report;
}

function git(cwd, args) {
  return execFileSync('git', args, { cwd, encoding: 'utf8', maxBuffer: 16 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] });
}

function isSource(name, format, source) {
  if (!name.startsWith(source + '/')) return false;
  if (format === 'jacoco') return name.endsWith('.java') && !/(?:^|\/)(?:module|package)-info\.java$/.test(name);
  return /\.(?:js|jsx|ts|tsx)$/.test(name) && !/\.(?:test|spec)\.[^.]+$|\.d\.ts$/.test(name);
}

export function addedLines(diff) {
  const added = new Set();
  for (const hunk of diff.matchAll(/^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@/gm)) {
    const first = Number(hunk[1]);
    const count = hunk[2] === undefined ? 1 : Number(hunk[2]);
    for (let offset = 0; offset < count; offset++) added.add(first + offset);
  }
  return added;
}

function readChanges(base, cwd, source, format) {
  let useBase = /^[a-f0-9]{40}$/i.test(base ?? '') && !/^0{40}$/.test(base);
  if (useBase) {
    try {
      git(cwd, ['cat-file', '-e', base + '^{commit}']);
    } catch {
      useBase = false;
    }
  }
  const diff = ['diff', '--no-ext-diff', '--no-textconv', '--no-renames', '--no-color'];
  const files = useBase
    ? git(cwd, [...diff, '--name-only', '-z', base, 'HEAD', '--', source])
    : git(cwd, ['ls-files', '-z', '--', source]);
  const changes = new Map();
  for (const name of new Set(files.split('\0').filter(Boolean))) {
    if (!isSource(name, format, source) || !existsSync(path.join(cwd, name))) continue;
    if (!useBase) {
      changes.set(name, null);
      continue;
    }
    const added = addedLines(git(cwd, [...diff, '--unified=0', base, 'HEAD', '--', name]));
    if (added.size > 0) changes.set(name, added);
  }
  return { changes, useBase };
}

export function measure(report, changes) {
  let covered = 0;
  let total = 0;
  const missing = [];
  const uncovered = [];
  for (const [file, added] of changes) {
    const lines = report.get(file);
    if (!lines) {
      missing.push(file);
      continue;
    }
    for (const [line, hit] of lines) {
      if (added && !added.has(line)) continue;
      total++;
      if (hit) covered++;
      else uncovered.push(file + ':' + line);
    }
  }
  return { covered, total, missing, uncovered };
}

function main() {
  const [format, reportFile, source] = process.argv.slice(2);
  if (!['jacoco', 'lcov'].includes(format) || !reportFile || !source) {
    throw new Error('Usage: node scripts/ci/coverage.mjs <jacoco|lcov> <report> <source-root>');
  }
  const cwd = process.cwd();
  const contents = readFileSync(reportFile, 'utf8');
  const report = format === 'jacoco' ? parseJaCoCo(contents, source) : parseLcov(contents, cwd);
  if (report.size === 0) throw new Error('Coverage report did not identify any source files: ' + reportFile);
  const { changes, useBase } = readChanges(process.env.CI_BASE, cwd, source, format);
  const result = measure(report, changes);
  const title = useBase ? 'Changed executable lines' : 'Tracked executable lines (comparison base unavailable)';
  const coverage = result.total ? (result.covered / result.total * 100).toFixed(2) + '%' : 'no executable lines in scope';
  const summary = title + ' in ' + source + ': ' + result.covered + '/' + result.total + ' (' + coverage + ')';
  console.log(summary);
  if (process.env.GITHUB_STEP_SUMMARY) appendFileSync(process.env.GITHUB_STEP_SUMMARY, summary + '\n');
  if (result.missing.length) throw new Error('Source missing from coverage report:\n' + result.missing.join('\n'));
  if (result.covered * 100 < result.total * 90) {
    throw new Error('Expected at least 90% line coverage. Uncovered lines:\n' + result.uncovered.join('\n'));
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
