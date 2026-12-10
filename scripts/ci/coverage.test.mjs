import assert from 'node:assert/strict';
import { test } from 'node:test';
import { addedLines, measure, parseJaCoCo, parseLcov } from './coverage.mjs';

test('counts executable JaCoCo lines and reports missing changed files', () => {
  const report = parseJaCoCo('<report name="app"><package name="io/example"><sourcefile name="App.java"><line nr="6" mi="0" ci="2" mb="1" cb="1"/><line nr="8" mi="2" ci="0" mb="0" cb="0"/></sourcefile></package></report>', 'services/event-service/src/main/java');
  const file = 'services/event-service/src/main/java/io/example/App.java';
  assert.deepEqual(measure(report, new Map([[file, new Set([6, 7, 8])], ['Missing.java', new Set([1])]])), {
    covered: 1, total: 2, missing: ['Missing.java'], uncovered: [file + ':8'],
  });
});

test('uses frontend LCOV hits and Git hunk destinations, excluding deletions', () => {
  const report = parseLcov('SF:src/App.tsx\nDA:3,1\nDA:4,0\nDA:5,1\nend_of_record\n', process.cwd());
  const changed = addedLines('@@ -2,0 +3,2 @@\n+one\n+two\n@@ -9 +10,0 @@\n-old');
  assert.deepEqual([...changed], [3, 4]);
  assert.deepEqual(measure(report, new Map([['apps/web/src/App.tsx', changed]])), {
    covered: 1, total: 2, missing: [], uncovered: ['apps/web/src/App.tsx:4'],
  });
});
