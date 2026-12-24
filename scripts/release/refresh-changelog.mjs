import { execFileSync } from 'node:child_process';
import { readFileSync, renameSync, rmSync, mkdtempSync, writeFileSync, statSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

export function refresh(target, generate, check = false) {
  const starting = readFileSync(target);
  const first = generate();
  const second = generate();
  if (!first.length || !first.equals(second)) {
    throw new Error('Generation was empty or changed between runs. Existing file was not modified. Finish publishing, fetch tags, and retry.');
  }
  const ensureUnchanged = () => {
    if (!readFileSync(target).equals(starting)) throw new Error('CHANGELOG.md changed locally during generation; review the edit and retry.');
  };
  ensureUnchanged();
  if (first.equals(starting)) return 'CHANGELOG.md is current.';
  if (check) throw new Error('CHANGELOG.md is stale. Fetch all published tags on the refresh branch, then run node scripts/release/refresh-changelog.mjs --write.');
  const dir = mkdtempSync(join(dirname(target), '.changelog-'));
  try {
    const pending = join(dir, 'CHANGELOG.md');
    writeFileSync(pending, first, { mode: statSync(target).mode & 0o777 });
    ensureUnchanged();
    renameSync(pending, target);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
  return 'CHANGELOG.md refreshed. Review the diff before updating the refresh PR.';
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  try {
    const [mode, extra] = process.argv.slice(2);
    if (extra || !['--check', '--write'].includes(mode)) throw new Error('Pass --check or --write.');
    const root = fileURLToPath(new URL('../../', import.meta.url));
    const notes = fileURLToPath(new URL('notes.mjs', import.meta.url));
    const generate = () => execFileSync(process.execPath, [notes, 'changelog'], {
      cwd: root, maxBuffer: 16 * 1024 * 1024, stdio: ['ignore', 'pipe', 'inherit'],
    });
    console.log(refresh(join(root, 'CHANGELOG.md'), generate, mode === '--check'));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
