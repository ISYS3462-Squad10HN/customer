import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const compose = readFileSync(new URL('../../infra/compose.dev.yml', import.meta.url), 'utf8');

test('services that hold the registry password silence the client that logs it', () => {
  const blocks = compose.split(/^(?=\S)/m).filter(block => block.includes('EUREKA_DEFAULT_ZONE:'));
  assert.equal(blocks.length, 1, 'the registry address belongs in the shared discovery settings only');
  assert.match(blocks[0], /^x-discovery-environment:/);
  assert.match(blocks[0], /^ {2}LOGGING_LEVEL_COM_NETFLIX_DISCOVERY_SHARED_TRANSPORT_DECORATOR: WARN$/m);
});
