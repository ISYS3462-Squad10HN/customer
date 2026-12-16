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
  | Exclude<Failure, { kind: 'expired' }>
  | { kind: 'loading' }
  | (PageOutcome & {
      pages: number;
      continuation: 'ready' | 'failed' | 'expired';
      focusAfterAppend: string | null;
    });

class InvalidSearch extends Error {}
class ExpiredCursor extends Error {}

export function useProviderPaging(query: string) {
  const page = usePagedResults<ProviderResult, string, Failure['kind']>({
    source: fetchProviderSearch,
    query,
    async load(cursor, signal) {
      const result = await fetchProviderSearch(query, signal, cursor);
      if (result.kind === 'expired') throw new ExpiredCursor();
      if (result.kind === 'invalid') throw new InvalidSearch();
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
        () => new ExpiredCursor(),
      ),
    failure: (cause) =>
      cause instanceof ExpiredCursor
        ? 'expired'
        : cause instanceof InvalidSearch
          ? 'invalid'
          : 'unavailable',
  });

  const appending = page.requestedCursor !== null;
  const expired = page.error === 'expired';
  const view: SearchView =
    page.error === 'invalid' || (!appending && (page.error || page.loading))
      ? {
          kind:
            page.error === 'expired' ? 'invalid' : (page.error ?? 'loading'),
        }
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
