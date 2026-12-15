import { useEffect, useReducer, useRef } from 'react';
import { featuredCities, marketFor } from './destinations';
import { followPortalLink } from '../../app/navigation';
import {
  searchHref,
  searchParams,
  type SearchCriteria,
} from './searchCriteria';
import { watchProviderSearch } from './providerSearch';
import type { ProviderResult } from './providerSearch';
import { providerPaging, startProviderPaging } from './providerPaging';
import type { SearchView } from './providerPaging';

const prices = new Intl.NumberFormat('en-US', {
  style: 'currency',
  currency: 'USD',
  currencyDisplay: 'code',
});
const providerCategories: Record<ProviderResult['category'], string> = {
  HOTEL: 'Hotel',
  HOMESTAY: 'Homestay',
  RESORT: 'Resort',
  MOTEL_HOSTEL: 'Motel or hostel',
};

export function ProviderSearchFeedback({
  state,
  retry,
  loadMore,
  loadingMore = false,
}: {
  state: SearchView;
  retry: () => void;
  loadMore: () => void;
  loadingMore?: boolean;
}) {
  const retrying = useRef(false);
  const firstNewHeading = useRef<HTMLHeadingElement>(null);
  const resultsStatus = useRef<HTMLParagraphElement>(null);
  function restart() {
    retrying.current = true;
    retry();
  }
  useEffect(() => {
    if (!retrying.current) return;
    resultsStatus.current?.focus();
    if (state.kind !== 'loading') retrying.current = false;
  }, [state]);
  const focusTarget = state.kind === 'results' ? state.focusAfterAppend : null;
  useEffect(() => {
    if (focusTarget !== null)
      (firstNewHeading.current ?? resultsStatus.current)?.focus();
  }, [focusTarget]);

  if (state.kind === 'loading')
    return (
      <p role="status" tabIndex={-1} ref={resultsStatus}>
        Searching for rooms…
      </p>
    );
  if (state.kind === 'invalid') {
    return (
      <p
        ref={resultsStatus}
        tabIndex={-1}
        className="rs-status rs-status--error"
        role="alert"
      >
        Check your search criteria and try again.
      </p>
    );
  }
  if (state.kind === 'unavailable') {
    return (
      <div className="discovery-search-error">
        <p
          ref={resultsStatus}
          tabIndex={-1}
          className="rs-status rs-status--error"
          role="alert"
        >
          Could not load rooms right now.
        </p>
        <button className="rs-button" type="button" onClick={restart}>
          Retry search
        </button>
      </div>
    );
  }
  if (state.providers.length === 0)
    return (
      <p role="status" tabIndex={-1} ref={resultsStatus}>
        No rooms found. Try different dates or fewer filters.
      </p>
    );
  return (
    <section aria-label="Provider results">
      <p role="status" ref={resultsStatus} tabIndex={-1}>
        {state.providers.length}{' '}
        {state.providers.length === 1 ? 'provider' : 'providers'}{' '}
        {state.nextCursor ? 'shown' : 'found'}
      </p>
      <ul className="discovery-provider-list">
        {state.providers.map((provider) => (
          <li className="discovery-provider" key={provider.providerId}>
            <div>
              <h2
                ref={
                  provider.providerId === focusTarget
                    ? firstNewHeading
                    : undefined
                }
                tabIndex={provider.providerId === focusTarget ? -1 : undefined}
              >
                {provider.providerName}
              </h2>
              <p>{providerCategories[provider.category]}</p>
            </div>
            <div>
              <p>
                From{' '}
                <strong>{prices.format(provider.startingPricePerNight)}</strong>{' '}
                per night
              </p>
              <p>
                {provider.totalAvailableRooms}{' '}
                {provider.totalAvailableRooms === 1 ? 'room' : 'rooms'}{' '}
                available
              </p>
            </div>
          </li>
        ))}
      </ul>
      {state.continuation === 'expired' ? (
        <div className="discovery-search-error">
          <p className="rs-status rs-status--error" role="alert">
            These results can no longer be continued.
          </p>
          <button className="rs-button" type="button" onClick={restart}>
            Start search again
          </button>
        </div>
      ) : (
        state.nextCursor !== null && (
          <div className="discovery-search-error">
            {state.continuation === 'failed' && (
              <p className="rs-status rs-status--error" role="alert">
                Could not load more rooms.
              </p>
            )}
            {loadingMore && <p role="status">Loading more providers…</p>}
            <button
              className="rs-button"
              type="button"
              aria-disabled={loadingMore || undefined}
              onClick={loadMore}
            >
              {state.continuation === 'failed'
                ? 'Retry loading more'
                : 'Load more'}
            </button>
          </div>
        )
      )}
    </section>
  );
}

export function ProviderResults({ criteria }: { criteria: SearchCriteria }) {
  const query = searchParams(criteria).toString();
  const [{ view, request }, dispatch] = useReducer(
    providerPaging,
    undefined,
    startProviderPaging,
  );
  useEffect(() => {
    if (!request) return;
    return watchProviderSearch(
      query,
      (outcome) => dispatch({ type: 'reply', request, outcome }),
      request.cursor,
    );
  }, [query, request]);

  if (
    view.kind === 'results' &&
    view.providers.length === 0 &&
    marketFor(criteria.cityCode)?.hasSampleStays === false
  ) {
    return (
      <div className="discovery-search-error">
        <p role="status">
          No rooms found. This preview has no listings in {criteria.city}. Try
          another city with the same dates and filters.
        </p>
        <div className="discovery-alternatives">
          {featuredCities
            .filter((city) => city.country === criteria.country)
            .map((city) => {
              const href = searchHref({ ...criteria, ...city });
              return (
                <a
                  className="rs-button"
                  href={href}
                  key={city.cityCode}
                  onClick={(event) => followPortalLink(event, href)}
                >
                  Search {city.city}
                </a>
              );
            })}
        </div>
      </div>
    );
  }
  return (
    <ProviderSearchFeedback
      state={view}
      retry={() => dispatch({ type: 'restart' })}
      loadMore={() => dispatch({ type: 'more' })}
      loadingMore={request?.cursor != null}
    />
  );
}
