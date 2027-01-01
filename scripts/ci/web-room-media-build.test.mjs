import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const dockerfile = new URL('../../infra/docker/web.local.Dockerfile', import.meta.url);

test('the packaged web build accepts both room-media scopes without baked-in defaults', () => {
  const source = readFileSync(dockerfile, 'utf8');
  const buildStage = source.split(/^FROM\s+/im).find(stage => /^\S+\s+AS\s+build\s*$/im.test(stage.split('\n')[0]));
  assert.ok(buildStage, 'expected the web build stage');
  const instructions = buildStage.split('\n').map(line => line.trim());
  const compile = instructions.indexOf('RUN npm run build');
  assert.notEqual(compile, -1, 'expected the web build command');
  for (const name of ['VITE_LOCAL_ROOM_MEDIA_SCOPE', 'VITE_PMS_ROOM_MEDIA_ORIGINS']) {
    const declarations = instructions.slice(0, compile).filter(line => line === `ARG ${name}` || line.startsWith(`ARG ${name}=`));
    assert.deepEqual(declarations, [`ARG ${name}`], `declare ${name} before compiling; do not supply an owner default`);
  }
});
