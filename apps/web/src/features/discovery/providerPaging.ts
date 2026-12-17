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
type SearchFailure = Failure['kind'] | 'expired';

export type SearchView =
  | Failure
  | { kind: 'loading' }
  | (PageOutcome & {
      pages: number;
      continuation: 'ready' | 'failed' | 'expired' | 'rejected';
      focusAfterAppend: string | null;
    });

class InvalidSearch extends Error {}
class InvalidCursor extends Error {}

export function useProviderPaging(query: string) {
  const page = usePagedResults<ProviderResult, string, SearchFailure>({
    source: fetchProviderSearch,
    query,
    async load(cursor, signal) {
      const result = await fetchProviderSearch(query, signal, cursor);
      if (result.kind === 'invalid') {
        const invalidCursor = result.details?.some(
          (detail) =>
            detail.field === 'cursor' && detail.issue === 'ERR_INVALID_CURSOR',
        );
        throw invalidCursor ? new InvalidCursor() : new InvalidSearch();
      }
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
        () => new InvalidCursor(),
      ),
    failure: (cause) => {
      if (cause instanceof InvalidCursor) return 'expired';
      return cause instanceof InvalidSearch ? 'invalid' : 'unavailable';
    },
  });

  const appending = page.requestedCursor !== null;
  const expired = page.error === 'expired';
  const view: SearchView =
    !appending && (page.error || page.loading)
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
          continuation: expired
            ? 'expired'
            : page.error === 'invalid'
              ? 'rejected'
              : page.error
                ? 'failed'
                : 'ready',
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
