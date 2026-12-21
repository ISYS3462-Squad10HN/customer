import type { ApiRequest } from './http';

export class ApiFailure extends Error {
  constructor(public readonly status: number) {
    super('Request failed');
  }
}

export async function* readPages<T>(
  request: ApiRequest,
  path: string,
  signal: AbortSignal,
  decode: (item: unknown) => T,
) {
  const cursors = new Set<string>();
  let url = path;
  for (;;) {
    signal.throwIfAborted();
    const response = await request(url, { signal });
    if (response.status !== 200) throw new ApiFailure(response.status);
    const value: unknown = await response.json();
    if (
      !value ||
      typeof value !== 'object' ||
      !('items' in value) ||
      !Array.isArray(value.items) ||
      !('nextCursor' in value)
    )
      throw new ApiFailure(502);
    const next = value.nextCursor;
    if (
      next !== null &&
      (typeof next !== 'string' || !next || cursors.has(next))
    )
      throw new ApiFailure(502);
    yield value.items.map(decode) as T[];
    if (next === null) return;
    cursors.add(next);
    url = path + '?' + new URLSearchParams({ cursor: next });
  }
}
