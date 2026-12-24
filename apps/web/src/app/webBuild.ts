// Match the stable web tags in scripts/release/plan.mjs. Never embed the raw event payload.
function record(tag: string, published: string) {
  if (
    typeof tag !== 'string' ||
    !/^web\/v(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)$/.test(tag) ||
    typeof published !== 'string' ||
    !/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$/.test(published) ||
    !Number.isFinite(Date.parse(published)) ||
    new Date(published).toISOString().slice(0, 10) !== published.slice(0, 10)
  )
    throw new Error('Expected a stable web tag and UTC publication date.');
  return { version: tag.slice(4), date: published.slice(0, 10) };
}
export function webBuild(
  tag?: string,
  published?: string,
  sha?: string,
  history?: string,
) {
  const revision =
    sha && /^[0-9a-f]{40}$/.test(sha) ? sha.slice(0, 8) : undefined;
  if (!tag)
    return {
      revision,
      version: undefined,
      date: undefined,
      previous: undefined,
    };
  if (!revision || !published)
    throw new Error('Missing web release revision or publication time.');
  const current = record(tag, published);
  const rows: unknown = JSON.parse(history || '[]');
  if (!Array.isArray(rows)) throw new Error('Invalid web history.');
  const previous = new Map<string, string>();
  for (const row of rows) {
    if (!Array.isArray(row) || row.length !== 2)
      throw new Error('Invalid release record.');
    const entry = record(row[0], row[1]);
    if (entry.version !== current.version && row[1] < published)
      previous.set(entry.version, row[1]);
  }
  return {
    ...current,
    revision,
    previous: history
      ? [...previous]
          .sort((left, right) => right[1].localeCompare(left[1]))
          .slice(0, 9)
          .map(([version, stamp]) => ({ version, date: stamp.slice(0, 10) }))
      : undefined,
  };
}
