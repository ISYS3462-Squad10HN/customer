// Offline evidence checker for Customer #85. Never calls a partner or logs raw rows.
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

function requireValid(condition, message) {
  if (!condition) throw new Error(message);
}

function fields(record, keys) {
  requireValid(
    record && typeof record === 'object' && !Array.isArray(record) &&
      Object.keys(record).length === keys.split(' ').length &&
      keys.split(' ').every(key => Object.hasOwn(record, key)),
    'Unexpected or missing fields',
  );
}

function distribution(times) {
  if (!times.length) return null;
  times.sort((a, b) => a - b);
  const percentile = p => times[Math.ceil(times.length * p) - 1];
  return { p50: percentile(0.5), p95: percentile(0.95), max: times.at(-1) };
}

export function audit(samples) {
  requireValid(Array.isArray(samples) && samples.length, 'Expected a nonempty sample array');
  const groups = new Map();
  const seen = new Set();
  for (const sample of samples) {
    fields(sample, 'id source evidence operation elapsedMs attempts outcome replies');
    const { id, source, evidence, operation, elapsedMs, attempts, outcome, replies } = sample;
    requireValid(Number.isSafeInteger(id) && id > 0 && !seen.has(id), 'Use unique positive sample numbers');
    seen.add(id);
    requireValid(['PP', 'PMS'].includes(source), 'Unknown source');
    requireValid(['synthetic', 'partner'].includes(evidence), 'Missing evidence type');
    requireValid(['search', 'rooms', 'detail'].includes(operation), 'Unknown operation');
    requireValid(Number.isFinite(elapsedMs) && elapsedMs >= 0, 'Invalid elapsed time');
    requireValid(Number.isSafeInteger(attempts) && attempts >= 1, 'Invalid attempt count');
    requireValid(['results', 'empty', 'missing', 'timeout', 'unavailable'].includes(outcome), 'Unknown outcome');
    requireValid(operation === 'detail' ? outcome !== 'empty' : outcome !== 'missing', 'Invalid absence outcome');
    requireValid(Array.isArray(replies), 'Missing reply observations');
    let accepted = 0;
    let discarded = 0;
    for (const reply of replies) {
      fields(reply, 'atMs matches current duplicate applied cached');
      const { atMs, matches, current, duplicate, applied, cached } = reply;
      requireValid(Number.isFinite(atMs) && atMs >= 0, 'Invalid reply time');
      requireValid([matches, current, duplicate, applied, cached].every(v => typeof v === 'boolean'),
        'Reply flags must be booleans');
      if (applied || cached) {
        requireValid(matches && current && !duplicate && atMs <= elapsedMs, 'Stale or mismatched reply used');
        requireValid(outcome !== 'timeout', 'Timeout cannot consume a reply');
      } else {
        discarded++;
      }
      if (cached) requireValid(applied && ['results', 'empty'].includes(outcome), 'Invalid success cache write');
      if (applied) accepted++;
    }
    const success = outcome === 'results' || outcome === 'empty';
    requireValid(accepted <= 1, 'Multiple replies applied');
    if (success || outcome === 'missing') requireValid(accepted === 1, 'No matching reply for definitive outcome');
    const key = [evidence, source, operation].join('/');
    if (!groups.has(key)) groups.set(key, {
      key, counts: {}, retries: 0, discarded: 0, all: [], successes: [],
    });
    const group = groups.get(key);
    group.all.push(elapsedMs);
    if (success) group.successes.push(elapsedMs);
    group.counts[outcome] = (group.counts[outcome] ?? 0) + 1;
    group.retries += attempts - 1;
    group.discarded += discarded;
  }
  return [...groups.values()].map(({ key, counts, retries, discarded, all, successes }) => ({
    key, samples: all.length, counts, retries, discarded,
    allMs: distribution(all), successMs: distribution(successes),
    aboveProvisional2000Ms: key.includes('/PMS/') ? all.filter(ms => ms > 2000).length : null,
  }));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const text = readFileSync(process.argv[2], 'utf8');
    console.log(JSON.stringify(audit(JSON.parse(text)), null, 2));
  } catch (error) {
    console.error(error instanceof SyntaxError || error.code || error instanceof TypeError
      ? 'Provide a readable, sanitized JSON file.' : error.message);
    process.exitCode = 1;
  }
}
