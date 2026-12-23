import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';

const dockerfiles = new URL('../../infra/docker/', import.meta.url);
const pinned = /^[^\s@]+:[^\s@:/]+@sha256:[a-f0-9]{64}$/;

function externalBases(text) {
  const stages = new Set();
  const bases = [];
  for (const [, image, stage] of text.matchAll(/^\s*FROM\s+(?:--\S+\s+)*(\S+)(?:\s+AS\s+(\S+))?/gim)) {
    if (!stages.has(image.toLowerCase())) bases.push(image);
    if (stage) stages.add(stage.toLowerCase());
  }
  return bases;
}

const unpinned = text => externalBases(text).filter(image => !pinned.test(image));

test('an external base needs both a readable tag and a digest', () => {
  const digest = `sha256:${'a'.repeat(64)}`;
  assert.deepEqual(unpinned(`FROM node:26@${digest} AS build\nFROM build AS test\nFROM --platform=linux/amd64 test\n`), []);
  for (const image of ['node:26', 'node', `node@${digest}`, `localhost:5000/node@${digest}`, 'node:26@sha256:abc', '${BASE}']) {
    assert.deepEqual(unpinned(`FROM node:26@${digest} AS build\nfrom ${image} as runtime\n`), [image]);
  }
  assert.deepEqual(unpinned('FROM build\nFROM scratch AS build\n'), ['build', 'scratch']);
});

test('every application Dockerfile pins its external bases, with one digest per tag', () => {
  const files = readdirSync(dockerfiles).filter(name => name.endsWith('Dockerfile'));
  assert.ok(files.length > 0);
  const digests = new Map();
  for (const name of files) {
    const text = readFileSync(new URL(name, dockerfiles), 'utf8');
    assert.ok(externalBases(text).length > 0, `${name} has no external base`);
    assert.deepEqual(unpinned(text), [], `${name} has an external base without a tag and digest. See scripts/ci/CONTEXT.md.`);
    for (const image of externalBases(text)) {
      const [tag, digest] = image.split('@');
      assert.equal(digests.get(tag) ?? digest, digest, `${name} pins another digest of ${tag} than the other Dockerfiles`);
      digests.set(tag, digest);
    }
  }
});
