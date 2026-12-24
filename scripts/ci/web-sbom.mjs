import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';

function check(ok, reason) {
  // Do not echo untrusted package metadata to the Actions log.
  if (!ok) throw new Error('Web SBOM: ' + reason);
}

function unique(values) {
  return new Set(values).size === values.length;
}

function parseInput(bytes, label) {
  try {
    return JSON.parse(bytes);
  } catch {
    // The parser's message can quote input before credential checks run.
    throw new Error('Web SBOM: invalid ' + label + ' JSON');
  }
}

export function inventory(raw, lockBytes, build) {
  const bom = parseInput(raw, 'SBOM');
  const lock = parseInput(lockBytes, 'lockfile');
  const root = lock.packages[''];
  const app = root.name + '@' + root.version;
  check(bom.bomFormat === 'CycloneDX' && bom.specVersion === '1.5' && bom.version === 1 &&
    Array.isArray(bom.components) && Array.isArray(bom.dependencies), 'expected CycloneDX 1.5');
  check(root.name === '@roomscanner/customer-web' && bom.metadata.component['bom-ref'] === app,
    'wrong application');
  check(/^[0-9a-f]{40}$/.test(build.revision) && /^\d+$/.test(build.run ?? '') &&
    /^\d+$/.test(build.attempt) && /^[0-9a-f]{64}$/.test(build.archive), 'invalid build identity');
  check(!/(?:https?:\/\/[^/\s"]+@|[?&](?:token|key|signature)=|(?:npm_|gh[pousr]_|github_pat_)[a-z0-9_]{16,}|-----BEGIN [^"]*PRIVATE KEY-----|_authToken)/i.test(JSON.stringify(bom)),
    'possible credential');

  const expected = new Map();
  for (const [path, entry] of Object.entries(lock.packages)) {
    if (!path) continue;
    const name = entry.name ?? path.split('node_modules/').at(-1);
    check(/^(?:@[\w.-]+\/)?[\w.-]+$/.test(name) && /^[\w.+-]+$/.test(entry.version),
      'invalid package identity');
    expected.set(name + '@' + entry.version, entry);
  }
  const refs = new Set([app]);
  // Publish an allowlist only. Registry URLs, author fields and arbitrary npm
  // properties never enter the downloadable report.
  const components = bom.components.map(item => {
    const ref = item['bom-ref'];
    const entry = expected.get(ref);
    check(entry && !refs.has(ref) && item.type === 'library' && typeof item.name === 'string' &&
      ref === item.name + '@' + item.version && item.version === entry.version &&
      item.purl === 'pkg:npm/' + ref.replace(/^@/, '%40'), 'unexpected package');
    const digest = item.hashes?.find(hash => hash.alg === 'SHA-512')?.content;
    check(/^[a-f0-9]{128}$/.test(digest) &&
      'sha512-' + Buffer.from(digest, 'hex').toString('base64') === entry.integrity,
      'integrity mismatch');
    refs.add(ref);
    return { type: 'library', 'bom-ref': ref, name: item.name, version: item.version,
      scope: entry.dev ? 'optional' : 'required', purl: item.purl,
      hashes: [{ alg: 'SHA-512', content: digest }] };
  });
  check(components.length === expected.size && components.length > 0, 'missing locked packages');
  const dependencies = bom.dependencies.map(({ ref, dependsOn }) => {
    check(refs.has(ref) && Array.isArray(dependsOn) && unique(dependsOn) &&
      dependsOn.every(id => refs.has(id)), 'invalid dependency edge');
    return { ref, dependsOn };
  });
  check(dependencies.length === refs.size && unique(dependencies.map(d => d.ref)), 'incomplete graph');
  const direct = dependencies.find(d => d.ref === app).dependsOn;
  for (const name of Object.keys({ ...root.dependencies, ...root.devDependencies })) {
    // Root requirements may be ranges. The graph names the exact package resolved at the root,
    // not the declared range or another version nested under a different dependency.
    const entry = lock.packages['node_modules/' + name];
    check(entry && (entry.name ?? name) === name && direct.includes(name + '@' + entry.version),
      'missing direct dependency');
  }
  const report = {
    bomFormat: 'CycloneDX', specVersion: '1.5', version: 1,
    metadata: { component: { type: 'application', name: root.name, version: root.version, 'bom-ref': app } },
    components, dependencies,
  };
  check(!/https?:\/\/|file:|_authToken|github_pat_|-----BEGIN|(?:gh[pousr]_|npm_)[a-z0-9_]{16,}/i.test(JSON.stringify(report)),
    'unsafe report');
  return { report, identity: { revision: build.revision, run: build.run, attempt: build.attempt,
    webArchiveSha256: build.archive, lockSha256: createHash('sha256').update(lockBytes).digest('hex') } };
}

function generate() {
  // npm diagnostics can include package metadata. Keep both streams out of Actions logs.
  const args = ['sbom', '--sbom-format=cyclonedx', '--package-lock-only', '--offline',
    '--ignore-scripts', '--include=dev', '--include=optional', '--include=peer', '--logs-max=0'];
  const windows = process.platform === 'win32';
  const result = spawnSync(windows ? 'cmd.exe' : 'npm',
    windows ? ['/d', '/c', 'npm.cmd', ...args] : args, {
      cwd: 'apps/web', stdio: ['ignore', 'pipe', 'ignore'], maxBuffer: 16 * 1024 * 1024,
    });
  if (result.error || result.status !== 0) {
    console.error('Web SBOM: generation failed');
    process.exit(1);
  }
  return result.stdout;
}

if (import.meta.main) {
  const [input, directory] = process.argv.slice(2);
  const raw = input === '--generate' ? generate() : readFileSync(input);
  const { report, identity } = inventory(raw, readFileSync('apps/web/package-lock.json'), {
    revision: process.env.GITHUB_SHA, run: process.env.GITHUB_RUN_ID,
    attempt: process.env.GITHUB_RUN_ATTEMPT,
    archive: readFileSync('ci-images/web.sha256', 'utf8').split(/\s+/)[0],
  });
  for (const [name, value] of [['web.cdx.json', report], ['build.json', identity]]) {
    writeFileSync(directory + '/' + name, JSON.stringify(value, null, 2) + '\n', { flag: 'wx' });
  }
  console.log('Verified ' + report.components.length + ' locked web packages for ' + identity.revision);
}
