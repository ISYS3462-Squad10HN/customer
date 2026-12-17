import type { FailureInfo } from './discoveryRequest';
import { watchProviderSearch } from './providerSearch';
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
      pageFailure?: FailureInfo;
    });

class InvalidSearch extends Error {}
class SearchFailure extends Error {
  constructor(readonly outcome: Failure) {
    super(outcome.kind);
  }
}

export function useProviderPaging(query: string) {
  const page = usePagedResults<ProviderResult, string, Failure>({
    source: fetchProviderSearch,
    query,
    async load(cursor, signal) {
      const result = await new Promise<ProviderSearchOutcome>(
        (resolve, reject) => {
          const cancel = watchProviderSearch(query, resolve, cursor);
          signal.addEventListener(
            'abort',
            () => {
              cancel();
              reject(signal.reason);
            },
            { once: true },
          );
        },
      );
      if (result.kind !== 'results') throw new SearchFailure(result);
      return { items: result.providers, nextCursor: result.nextCursor };
    },
    merge: (previous, incoming, cursor, seen) =>
      appendPage(
        previous,
        incoming,
        cursor,
        seen,
        (row) => row.providerId.toLowerCase(),
        () => new InvalidSearch(),
      ),
    failure: (cause) =>
      cause instanceof SearchFailure
        ? cause.outcome
        : { kind: cause instanceof InvalidSearch ? 'invalid' : 'unavailable' },
  });

  const appending = page.requestedCursor !== null;
  const expired = page.error?.kind === 'invalid';
  const view: SearchView =
    !appending && (page.error || page.loading)
      ? (page.error ?? { kind: 'loading' })
      : {
          kind: 'results',
          pages: page.pageCount,
          pageFailure: page.error,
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
    loadMore: page.error?.kind === 'unavailable' ? page.retry : page.loadMore,
  };
}
