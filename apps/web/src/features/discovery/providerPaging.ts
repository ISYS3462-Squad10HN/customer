import type { FailureInfo } from './discoveryRequest';
import type { ProviderSearchOutcome } from './providerSearch';

type PageOutcome = Extract<ProviderSearchOutcome, { kind: 'results' }>;
type Failure = Exclude<ProviderSearchOutcome, PageOutcome>;
type RequestPage = { cursor: string | null };

export type SearchView =
  | Failure
  | { kind: 'loading' }
  | (PageOutcome & {
      pages: number;
      continuation: 'ready' | 'failed' | 'expired';
      focusAfterAppend: string | null;
      pageFailure?: FailureInfo;
    });

export type ProviderPaging = { view: SearchView; request: RequestPage | null };

type PagingAction =
  | { type: 'restart' }
  | { type: 'more' }
  | { type: 'reply'; request: RequestPage; outcome: ProviderSearchOutcome };

export function startProviderPaging(): ProviderPaging {
  return { view: { kind: 'loading' }, request: { cursor: null } };
}

export function providerPaging(
  state: ProviderPaging,
  action: PagingAction,
): ProviderPaging {
  if (action.type === 'restart')
    return state.request ? state : startProviderPaging();
  if (action.type === 'more') {
    const { view } = state;
    if (
      state.request ||
      view.kind !== 'results' ||
      view.nextCursor === null ||
      view.continuation === 'expired'
    )
      return state;
    return {
      view: { ...view, continuation: 'ready' },
      request: { cursor: view.nextCursor },
    };
  }

  if (action.request !== state.request) return state;
  const { outcome } = action;
  const previous = state.view.kind === 'results' ? state.view : null;
  if (outcome.kind !== 'results') {
    return {
      request: null,
      view: previous
        ? {
            ...previous,
            pageFailure: outcome,
            continuation: outcome.kind === 'invalid' ? 'expired' : 'failed',
          }
        : outcome,
    };
  }

  const providers = [...(previous?.providers ?? [])];
  const seen = new Set(
    providers.map((provider) => provider.providerId.toLowerCase()),
  );
  for (const provider of outcome.providers) {
    if (seen.has(provider.providerId.toLowerCase())) continue;
    seen.add(provider.providerId.toLowerCase());
    providers.push(provider);
  }
  const expired =
    outcome.nextCursor !== null &&
    (outcome.nextCursor === action.request.cursor ||
      providers.length === previous?.providers.length);
  return {
    request: null,
    view: {
      ...outcome,
      pages: (previous?.pages ?? 0) + 1,
      providers,
      continuation: expired ? 'expired' : 'ready',
      focusAfterAppend: previous
        ? (providers[previous.providers.length]?.providerId ??
          (outcome.nextCursor === null || expired ? '' : null))
        : null,
    },
  };
}
