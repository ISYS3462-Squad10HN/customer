import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';

const workflow = (name) => readFileSync(
  new URL(`../../.github/workflows/${name}.yml`, import.meta.url), 'utf8');
const javaJob = workflow('ci').split('  java:\n')[1].split('\n  web:')[0];
const steps = javaJob.split(/\n(?=      - )/);
const step = (id) => {
  const result = steps.find((text) => text.includes(`\n        id: ${id}\n`));
  assert.ok(result, `Java CI step missing: ${id}`);
  return result;
};
const value = (text, key) => text.match(new RegExp(`^ {8,10}${key}: (.+)$`, 'm'))?.[1];
const condition = (text) => {
  const [, first, folded] = text.match(/^ {8}if: (.+)((?:\n {10}\S[^\n]*)*)/m);
  return first === '>-' ? folded.trim().split(/\s+/).join(' ') : first;
};

const restoreIds = ['maven-exact', 'maven-seed', 'maven-legacy-seed', 'maven-fallback'];

function restoresAttempted(hits, event = 'pull_request') {
  return restoreIds.filter((id) => condition(step(id)).split(' && ').every((clause) => {
    if (clause === "github.event_name == 'pull_request'") return event === 'pull_request';
    const match = clause.match(/^steps\.(maven-[a-z-]+)\.outputs\.cache-hit != 'true'$/);
    assert.ok(match, `Unexpected restore predicate: ${clause}`);
    return !hits.includes(match[1]);
  }));
}

test('an exact main seed takes priority over an older current-PR prefix', () => {
  const ordered = steps.filter((text) => restoreIds.some((id) => step(id) === text));
  assert.deepEqual(ordered, restoreIds.map(step));
  for (const id of restoreIds) {
    assert.match(value(step(id), 'uses'), /^actions\/cache\/restore@/);
    assert.equal(value(step(id), 'path'), '~/.m2/repository');
  }
  for (const id of restoreIds.slice(0, 3)) assert.equal(value(step(id), 'restore-keys'), undefined);
  assert.match(value(step('maven-fallback'), 'restore-keys'), /-jdk.*-verified-.*matrix\.name.*-$/);

  // These are the action results GitHub would provide if each step is reached.
  assert.deepEqual(restoresAttempted(['maven-exact', 'maven-seed', 'maven-fallback']), ['maven-exact']);
  assert.deepEqual(restoresAttempted(['maven-seed', 'maven-legacy-seed', 'maven-fallback']),
    ['maven-exact', 'maven-seed']);
  assert.deepEqual(restoresAttempted(['maven-legacy-seed', 'maven-fallback']),
    ['maven-exact', 'maven-seed', 'maven-legacy-seed']);
  assert.deepEqual(restoresAttempted(['maven-fallback']), restoreIds);
  assert.deepEqual(restoresAttempted([]), restoreIds);
  assert.deepEqual(restoresAttempted([], 'release'), []);
});

test('main seed readers match the protected writer before and after formatter warm-up', () => {
  const writer = value(workflow('maven-cache'), 'key');
  const formatter = value(step('maven-seed'), 'key');
  const legacy = value(step('maven-legacy-seed'), 'key');
  const recipeInput = ", '.github/workflows/maven-cache.yml'";
  assert.match(legacy, /-main-seed-\$\{\{ hashFiles\('pom.xml', 'services\/\*\*\/pom.xml', 'infra\/\*\*\/pom.xml', '\.mvn\/\*\*', 'mvnw', 'mvnw.cmd'\) \}\}$/);
  assert.ok(formatter.includes(recipeInput));
  assert.equal(formatter.replace(recipeInput, ''), legacy);
  assert.equal(writer, writer.includes(recipeInput) ? formatter : legacy);
  assert.equal(value(step('maven-cache'), 'if'), "github.event_name != 'pull_request'");
  assert.match(value(step('maven-cache'), 'uses'), /^actions\/cache@/);
});

test('only a formatter-ready verified PR job can publish its exact component cache', () => {
  const save = step('maven-save');
  assert.deepEqual(condition(save).split(' && '), [
    "github.event_name == 'pull_request'",
    'matrix.verify',
    "steps.maven-format.outcome == 'success'",
    "steps.maven-verify.outcome == 'success'",
    "steps.maven-coverage.outcome == 'success'",
    "steps.maven-exact.outputs.cache-hit != 'true'",
  ]);
  const keyOutput = '${{ steps.maven-exact.outputs.cache-primary-key }}';
  assert.equal(value(save, 'key'), keyOutput);
  assert.equal(value(step('maven-fallback'), 'key'), keyOutput);
  assert.match(value(step('maven-exact'), 'key'), /^roomscanner-maven-v2-.*-jdk.*outputs\.version.*-verified-/);
  assert.match(value(save, 'uses'), /^actions\/cache\/save@/);
  for (const gate of ['maven-format', 'maven-verify', 'maven-coverage']) {
    assert.ok(javaJob.indexOf(step(gate)) < javaJob.indexOf(save));
  }
});

test('PR summary labels the actual matched cache and distinguishes a cold miss', (t) => {
  const report = step('maven-report');
  assert.match(report, /EXACT_KEY:.*maven-exact\.outputs\.cache-matched-key/);
  assert.match(report, /SEED_KEY:.*maven-seed\.outputs\.cache-matched-key/);
  assert.match(report, /LEGACY_SEED_KEY:.*maven-legacy-seed\.outputs\.cache-matched-key/);
  assert.match(report, /FALLBACK_KEY:.*maven-fallback\.outputs\.cache-matched-key/);
  const script = report.split('        run: |\n')[1];
  const temp = mkdtempSync(join(tmpdir(), 'roomscanner-cache-summary-'));
  t.after(() => rmSync(temp, { recursive: true, force: true }));
  for (const [envKey, label] of [
    ['EXACT_KEY', 'Exact verified component'],
    ['SEED_KEY', 'Matching formatter-ready main seed'],
    ['LEGACY_SEED_KEY', 'Matching legacy main seed (formatter not prewarmed)'],
    ['FALLBACK_KEY', 'Older verified component fallback'],
    [null, 'Cold miss'],
  ]) {
    const summary = join(temp, envKey ?? 'miss');
    execFileSync('bash', ['-eu', '-c', script], { env: {
      GITHUB_STEP_SUMMARY: summary,
      CI_MODULE: 'api-gateway',
      EXACT_KEY: '',
      SEED_KEY: '',
      LEGACY_SEED_KEY: '',
      FALLBACK_KEY: '',
      ...(envKey ? { [envKey]: 'actual-key' } : {}),
    } });
    assert.equal(readFileSync(summary, 'utf8'),
      `### Maven dependencies: api-gateway\n\n${label}\n${envKey ? 'Matched cache key: `actual-key`\n' : ''}`);
  }
});
