import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { addedLines, measure, parseJaCoCo, parseLcov } from './coverage.mjs';

test('counts executable JaCoCo lines and reports missing changed files', () => {
  const report = parseJaCoCo('<report name="app"><package name="io/example"><sourcefile name="App.java"><line nr="6" mi="0" ci="2" mb="1" cb="1"/><line nr="8" mi="2" ci="0" mb="0" cb="0"/></sourcefile></package></report>', 'services/event-service/src/main/java');
  const file = 'services/event-service/src/main/java/io/example/App.java';
  assert.deepEqual(measure(report, new Map([[file, new Set([6, 7, 8])], ['Missing.java', new Set([1])]])), {
    covered: 1, total: 2, missing: ['Missing.java'], uncovered: [file + ':8'],
  });
});

test('counts self-closing JaCoCo source files as empty without consuming the following file', () => {
  const source = 'services/review-service/src/main/java';
  const report = parseJaCoCo(
    '<report name="app"><package name="io/empty"/><package name="io/example">'
    + '<sourcefile name="Empty.java"/><sourcefile name="AlsoEmpty.java" />'
    + '<sourcefile name="Occupied.java"><line nr="3" mi="0" ci="1"/>'
    + '<line nr="4" mi="2" ci="0"/></sourcefile>'
    + '<sourcefile name="PairedEmpty.java"></sourcefile><sourcefile name="LastEmpty.java"/>'
    + '</package><package name="io/next"><sourcefile name="Next.java">'
    + '<line nr="7" mi="0" ci="1"/></sourcefile></package></report>',
    source,
  );
  const file = (name) => source + '/io/example/' + name;
  assert.deepEqual(report, new Map([
    [file('Empty.java'), new Map()], [file('AlsoEmpty.java'), new Map()],
    [file('Occupied.java'), new Map([[3, true], [4, false]])],
    [file('PairedEmpty.java'), new Map()], [file('LastEmpty.java'), new Map()],
    [source + '/io/next/Next.java', new Map([[7, true]])],
  ]));
  assert.deepEqual(measure(report, new Map([
    [file('Empty.java'), new Set([3, 4])],
    [file('Occupied.java'), new Set([3, 4])],
    [file('LastEmpty.java'), new Set([1])],
    [file('Omitted.java'), new Set([3])],
  ])), {
    covered: 1, total: 2, missing: [file('Omitted.java')], uncovered: [file('Occupied.java') + ':4'],
  });
});

test('JaCoCo CLI accepts represented empty files but still fails missing sources and coverage below 90%', (t) => {
  const cwd = mkdtempSync(path.join(tmpdir(), 'roomscanner-coverage-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const source = 'src/main/java';
  const packageDir = path.join(cwd, source, 'example');
  mkdirSync(packageDir, { recursive: true });
  writeFileSync(path.join(packageDir, 'Empty.java'), 'interface Empty {}\n');
  writeFileSync(path.join(packageDir, 'Occupied.java'), 'class Occupied {}\n');
  execFileSync('git', ['init', '-q'], { cwd });
  execFileSync('git', ['add', source], { cwd });
  const report = path.join(cwd, 'jacoco.xml');
  const runner = fileURLToPath(new URL('./coverage.mjs', import.meta.url));
  const run = (files) => {
    writeFileSync(report, '<report name="app"><package name="example">'
      + '<sourcefile name="Empty.java"/>' + files + '</package></report>');
    return spawnSync(process.execPath, [runner, 'jacoco', report, source], {
      cwd, encoding: 'utf8', env: { ...process.env, CI_BASE: '', GITHUB_STEP_SUMMARY: '' },
    });
  };
  const occupied = (missed, covered) => '<sourcefile name="Occupied.java">'
    + '<line nr="1" mi="' + missed + '" ci="' + covered + '"/></sourcefile>';
  const green = run(occupied(0, 1));
  assert.equal(green.status, 0, green.stderr);
  assert.match(green.stdout, /1\/1 \(100\.00%\)/);

  const exactlyNinety = run('<sourcefile name="Occupied.java">'
    + Array.from({ length: 10 }, (_, index) => '<line nr="' + (index + 1)
      + '" mi="' + (index === 9 ? 1 : 0) + '" ci="' + (index === 9 ? 0 : 1) + '"/>').join('')
    + '</sourcefile>');
  assert.equal(exactlyNinety.status, 0, exactlyNinety.stderr);
  assert.match(exactlyNinety.stdout, /9\/10 \(90\.00%\)/);

  const red = run(occupied(1, 0));
  assert.equal(red.status, 1);
  assert.match(red.stderr, /Expected at least 90% line coverage/);
  assert.match(red.stderr, /src\/main\/java\/example\/Occupied\.java:1/);

  const missing = run('');
  assert.equal(missing.status, 1);
  assert.match(missing.stderr, /Source missing from coverage report:\r?\n/);
  assert.match(missing.stderr, /src\/main\/java\/example\/Occupied\.java/);
});

test('uses frontend LCOV hits and Git hunk destinations, excluding deletions', () => {
  const report = parseLcov('SF:src/App.tsx\nDA:3,1\nDA:4,0\nDA:5,1\nend_of_record\n', process.cwd());
  const changed = addedLines('@@ -2,0 +3,2 @@\n+one\n+two\n@@ -9 +10,0 @@\n-old');
  assert.deepEqual([...changed], [3, 4]);
  assert.deepEqual(measure(report, new Map([['apps/web/src/App.tsx', changed]])), {
    covered: 1, total: 2, missing: [], uncovered: ['apps/web/src/App.tsx:4'],
  });
});
