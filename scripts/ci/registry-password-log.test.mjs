import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const compose = readFileSync(new URL('../../infra/compose.dev.yml', import.meta.url), 'utf8');

test('shared Eureka configuration keeps authentication out of the registry address', () => {
  const blocks = compose.split(/^(?=\S)/m).filter(block => block.includes('EUREKA_DEFAULT_ZONE:'));
  assert.equal(blocks.length, 1, 'the registry address belongs in the shared discovery settings only');
  assert.match(blocks[0], /^x-discovery-environment:/);
  assert.match(blocks[0], /^ {2}EUREKA_DEFAULT_ZONE: "http:\/\/service-registry:8761\/eureka\/"$/m);
  assert.match(blocks[0], /^ {2}EUREKA_AUTH_PASSWORD: "\$\{REGISTRY_PASSWORD:\?[^}]+\}"$/m);
});
