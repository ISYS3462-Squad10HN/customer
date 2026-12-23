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

test('Java jobs start together instead of queueing behind a job cap', () => {
  assert.doesNotMatch(javaJob, /max-parallel/);
});

test('PR jobs read the main seed and never save a cache of their own', () => {
  const cacheSteps = steps.filter((text) => /uses: actions\/cache/.test(text));
  assert.deepEqual(cacheSteps, [step('maven-cache'), step('maven-seed')]);
  assert.equal(value(step('maven-cache'), 'if'), "github.event_name != 'pull_request'");
  assert.equal(value(step('maven-seed'), 'if'), "github.event_name == 'pull_request'");
  assert.match(value(step('maven-seed'), 'uses'), /^actions\/cache\/restore@/);
  assert.equal(value(step('maven-seed'), 'path'), '~/.m2/repository');
});

test('PR jobs use the key and fallback prefix that the protected main writer uses', () => {
  const writer = workflow('maven-cache');
  assert.equal(value(step('maven-seed'), 'key'), value(writer, 'key'));
  assert.equal(value(step('maven-seed'), 'restore-keys'), value(writer, 'restore-keys'));
});

test('the main seed includes the SBOM plugin version that Java jobs run', () => {
  const plugin = /org\.cyclonedx:cyclonedx-maven-plugin:[\d.]+:makeBom/;
  const [used] = javaJob.match(plugin);
  assert.equal(workflow('maven-cache').match(plugin)?.[0], used);
});

test('the main seed runs one module online, then repeats it without Maven Central', () => {
  // Surefire resolves its JUnit provider only when tests run, so go-offline misses it.
  const runs = workflow('maven-cache').split('\n').filter((line) => /mvn .* -pl \S+ .*\bverify$/.test(line));
  assert.deepEqual(runs.map((line) => /--offline/.test(line)), [false, true]);
  const modules = runs.map((line) => line.match(/-pl (\S+)/)[1]);
  assert.equal(modules[0], modules[1]);
});

test('PR summary labels the actual matched cache and distinguishes a cold miss', (t) => {
  const report = step('maven-report');
  assert.match(report, /EXACT_HIT:.*maven-seed\.outputs\.cache-hit/);
  assert.match(report, /MATCHED_KEY:.*maven-seed\.outputs\.cache-matched-key/);
  const script = report.split('        run: |\n')[1];
  const temp = mkdtempSync(join(tmpdir(), 'roomscanner-cache-summary-'));
  t.after(() => rmSync(temp, { recursive: true, force: true }));
  for (const [exactHit, matchedKey, label] of [
    ['true', 'actual-key', 'Current main seed'],
    ['false', 'actual-key', 'Older main seed'],
    ['', '', 'Cold miss'],
  ]) {
    const summary = join(temp, label);
    execFileSync('bash', ['-eu', '-c', script], { env: {
      GITHUB_STEP_SUMMARY: summary,
      CI_MODULE: 'api-gateway',
      EXACT_HIT: exactHit,
      MATCHED_KEY: matchedKey,
    } });
    assert.equal(readFileSync(summary, 'utf8'),
      `### Maven dependencies: api-gateway\n\n${label}\n${matchedKey ? 'Matched cache key: `actual-key`\n' : ''}`);
  }
});
