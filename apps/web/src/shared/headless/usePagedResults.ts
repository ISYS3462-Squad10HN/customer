import { useEffect, useState } from 'react';

type Cursor = string | null;
export type Page<T> = { items: T[]; nextCursor: Cursor; partial?: true };
type Snapshot<T> = { page: Page<T>; seen: string[] };
type Memory<T, Q> = {
  read(query: Q): Snapshot<T> | undefined;
  write(query: Q, page: Page<T>, seen: string[]): void;
  forget(query: Q): void;
  // Optional request-generation fence for caches invalidated by external hints.
  revision?(query: Q): number;
};

// The first copy owns its position and data. A final page may contain only repeats.
export function appendPage<T>(
  previous: readonly T[],
  page: Page<T>,
  cursor: Cursor,
  seen: readonly string[],
  id: (item: T) => string,
  invalid: () => Error,
): T[] {
  const rows = new Map(previous.map((item) => [id(item), item]));
  for (const item of page.items) {
    const key = id(item);
    if (!rows.has(key)) rows.set(key, item);
  }
  const next = page.nextCursor;
  if (
    next !== null &&
    (next === cursor ||
      seen.includes(next) ||
      (rows.size === previous.length && !page.partial))
  )
    throw invalid();
  return [...rows.values()];
}

type Options<T, Q extends string, E> = {
  source: unknown;
  query: Q;
  memory?: Memory<T, Q>;
  load(cursor: Cursor, signal: AbortSignal): Promise<Page<T>>;
  merge(previous: T[], page: Page<T>, cursor: Cursor, seen: string[]): T[];
  failure(error: unknown): E;
  hideOnError?(error: E): boolean;
  retainOnRefreshError?(error: E): boolean;
};

// A request captures the feature loader for one source, query and session.
export function usePagedResults<T, Q extends string, E>(
  options: Options<T, Q, E>,
) {
  const { source, query, memory } = options;
  function first(saved?: Snapshot<T>, refreshFallback?: Page<T>) {
    return {
      options,
      memoryRevision: memory?.revision?.(query),
      cursor: null as Cursor,
      previous: undefined as Page<T> | undefined,
      seen: saved?.seen ?? [],
      saved: saved?.page,
      refreshFallback,
    };
  }

  const [stored, setRequest] = useState(() => first(memory?.read(query)));
  type Result = {
    request: typeof stored;
    page?: Page<T>;
    error?: E;
    memoryRevision?: number;
  };
  const [result, setResult] = useState<Result | null>(null);
  // Never show another group or session's rows while the new effect starts.
  const request =
    stored.options.source === source &&
    stored.options.query === query &&
    stored.options.memory === memory
      ? stored
      : first();
  if (request !== stored) setRequest(request);

  useEffect(() => {
    if (request.saved) return;
    const controller = new AbortController();
    const { cursor, previous, seen, options: owner } = request;
    const { signal } = controller;
    // An initial read starts a new snapshot, including StrictMode effect replay.
    // A continuation must retain the generation of the page it appends to.
    const memoryRevision =
      cursor === null && !previous
        ? owner.memory?.revision?.(owner.query)
        : request.memoryRevision;
    async function read() {
      try {
        const incoming = await owner.load(cursor, signal);
        if (signal.aborted) return;
        const items = owner.merge(
          previous?.items ?? [],
          incoming,
          cursor,
          seen,
        );
        const page: Page<T> = { ...incoming, items };
        if (previous?.partial) page.partial = true;
        if (owner.memory?.revision?.(owner.query) === memoryRevision) {
          owner.memory?.write(
            owner.query,
            page,
            cursor === null ? seen : [...seen, cursor],
          );
        }
        setResult({ request, page, memoryRevision });
      } catch (cause) {
        if (!signal.aborted)
          setResult({ request, error: owner.failure(cause) });
      }
    }
    void read();
    return () => controller.abort();
  }, [request]);

  const current = result?.request === request ? result : null;
  const page = request.saved ?? current?.page;
  const error = current?.error;
  const hidden = error !== undefined && options.hideOnError?.(error);
  const fallback =
    error !== undefined && options.retainOnRefreshError?.(error)
      ? (request.refreshFallback ?? request.previous)
      : request.previous;
  const visible = hidden ? undefined : (page ?? fallback);
  const items = visible?.items ?? [];
  const nextCursor = page?.nextCursor ?? null;
  const loading = !page && !current;
  const status = loading
    ? 'loading'
    : error
      ? 'error'
      : items.length
        ? 'results'
        : 'empty';
  function replace(next: typeof request) {
    setRequest((active) => (active === request ? next : active));
  }
  return {
    items,
    partial: visible?.partial === true,
    status,
    // Each consumed cursor represents one completed continuation. A pending
    // or failed request must not deepen the saved search position.
    pageCount:
      request.seen.length + Number(request.cursor !== null) + Number(!!page),
    error,
    loading,
    nextCursor,
    hasMore: nextCursor !== null,
    loadingMore: loading && request.cursor !== null,
    requestedCursor: request.cursor,
    firstAdded:
      request.cursor !== null
        ? page?.items[request.previous?.items.length ?? 0]
        : undefined,
    retry() {
      if (error && !hidden) replace({ ...request });
    },
    refresh() {
      memory?.forget(query);
      replace(
        first(undefined, options.retainOnRefreshError ? visible : undefined),
      );
    },
    loadMore() {
      if (nextCursor === null) return;
      replace({
        options,
        memoryRevision: current?.memoryRevision ?? request.memoryRevision,
        cursor: nextCursor,
        previous: page,
        saved: undefined,
        refreshFallback: undefined,
        seen:
          request.cursor === null
            ? request.seen
            : [...request.seen, request.cursor],
      });
    },
  };
}
