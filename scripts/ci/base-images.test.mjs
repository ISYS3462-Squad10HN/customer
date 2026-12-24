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

test('the fixture image carries the label that keeps it out of releases and Testing acceptance', () => {
  const read = path => readFileSync(new URL(path, dockerfiles), 'utf8');
  const label = 'io.roomscanner.fixture';
  // Every fixture target is built from the runtime stage, so each one inherits the label.
  const [build, runtime, ...targets] = read('discovery.fixture.Dockerfile').split(/^FROM /m).slice(1);
  assert.match(build, / AS build\s/);
  assert.match(runtime, / AS runtime\s/);
  assert.ok(targets.length > 0 && targets.every(stage => stage.startsWith('runtime AS ')));
  assert.match(runtime, new RegExp(`^LABEL ${label.replaceAll('.', '\\.')}=true$`, 'm'));
  for (const reader of ['../../scripts/release/publish-main-images.sh', '../../scripts/release/testing_poll.py']) {
    assert.ok(read(reader).includes(label), `${reader} must check ${label}`);
  }
});

test('the local and fixture Maven builders share the Maven pin and project Java major', () => {
  const pom = readFileSync(new URL('../../pom.xml', import.meta.url), 'utf8');
  const java = pom.match(/<java\.version>(\d+)<\/java\.version>/)?.[1];
  assert.ok(java, 'pom.xml must declare a numeric Java major');
  const builders = ['service.local.Dockerfile', 'discovery.fixture.Dockerfile'].map(name => {
    const bases = externalBases(readFileSync(new URL(name, dockerfiles), 'utf8'));
    const maven = bases.find(image => image.startsWith('maven:'));
    assert.ok(maven, name + ' must use the Maven builder');
    const tag = maven.split('@')[0];
    assert.ok(tag.endsWith('-eclipse-temurin-' + java), name + ' must build with the Java major in pom.xml');
    return maven;
  });
  assert.equal(builders[0], builders[1], 'local and fixture builders must share the exact Maven pin');
});
