import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { test } from 'node:test';

const infra = new URL('../../infra/', import.meta.url);
const read = name => readFileSync(new URL(name, infra), 'utf8');

test('services that hold the registry password hide logins in their logs', () => {
  const blocks = read('compose.dev.yml').split(/^(?=\S)/m).filter(block => block.includes('EUREKA_DEFAULT_ZONE:'));
  assert.equal(blocks.length, 1, 'the registry address belongs in the shared discovery settings only');
  assert.match(blocks[0], /^x-discovery-environment:/);

  const pattern = blocks[0].match(/^ {2}LOGGING_PATTERN_CONSOLE: "%replace\((.*)\)\{'(.*)', '(.*)'\}"$/m);
  assert.ok(pattern, 'the console pattern must replace logins');
  const [, line, login, hidden] = pattern;
  assert.match(line, /%m%n%wEx$/, 'the message and the stack trace must both be covered');
  assert.equal('at http://registry:made-up@service-registry:8761/eureka/'.replace(new RegExp(login), hidden),
    'at http://***@service-registry:8761/eureka/');
});

test('no other Compose file replaces the log pattern', () => {
  const others = readdirSync(infra).filter(name => /^compose\..*\.yml$/.test(name) && name !== 'compose.dev.yml');
  for (const name of others) assert.doesNotMatch(read(name), /LOGGING_PATTERN/, name);
});
