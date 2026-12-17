import {
  appendPage,
  usePagedResults,
} from '../../shared/headless/usePagedResults';
import {
  fetchProviderSearch,
  type ProviderResult,
  type ProviderSearchOutcome,
} from './providerSearch';

type PageOutcome = Extract<ProviderSearchOutcome, { kind: 'results' }>;
type Failure = Exclude<ProviderSearchOutcome, PageOutcome>;

export type SearchView =
  | Failure
  | { kind: 'loading' }
  | (PageOutcome & {
      pages: number;
      continuation: 'ready' | 'failed' | 'expired';
      focusAfterAppend: string | null;
    });

type SearchFailure = 'invalid' | 'cursor' | 'location' | 'unavailable';
class InvalidSearch extends Error {
  constructor(readonly reason: SearchFailure = 'cursor') {
    super('Invalid search');
  }
}

export function useProviderPaging(query: string) {
  const page = usePagedResults<ProviderResult, string, SearchFailure>({
    source: fetchProviderSearch,
    query,
    async load(cursor, signal) {
      const result = await fetchProviderSearch(query, signal, cursor);
      if (result.kind === 'invalid')
        throw new InvalidSearch(result.reason ?? 'invalid');
      if (result.kind === 'unavailable') throw new Error('Search unavailable');
      return { items: result.providers, nextCursor: result.nextCursor };
    },
    merge: (previous, incoming, cursor, seen) =>
      appendPage(
        previous,
        incoming,
        cursor,
        seen,
        (row) => row.providerId,
        () => new InvalidSearch(),
      ),
    failure: (cause) =>
      cause instanceof InvalidSearch ? cause.reason : 'unavailable',
  });

  const appending = page.requestedCursor !== null;
  const expired = page.error === 'cursor';
  const invalid = page.error === 'invalid' || page.error === 'location';
  const view: SearchView = invalid
    ? {
        kind: 'invalid',
        ...(page.error === 'location' ? { reason: 'location' as const } : {}),
      }
    : !appending && (page.error || page.loading)
      ? page.error === 'cursor'
        ? { kind: 'invalid', reason: 'cursor' }
        : { kind: page.error === 'unavailable' ? 'unavailable' : 'loading' }
      : {
          kind: 'results',
          pages: page.pageCount,
          providers: page.items,
          nextCursor:
            page.loadingMore || page.error
              ? page.requestedCursor
              : page.nextCursor,
          continuation: expired ? 'expired' : page.error ? 'failed' : 'ready',
          focusAfterAppend:
            page.firstAdded?.providerId ??
            (appending &&
            (expired || (!page.loading && !page.error && !page.hasMore))
              ? ''
              : null),
        };

  return {
    view,
    loadingMore: page.loadingMore,
    retry: page.refresh,
    loadMore: page.error === 'unavailable' ? page.retry : page.loadMore,
  };
}
