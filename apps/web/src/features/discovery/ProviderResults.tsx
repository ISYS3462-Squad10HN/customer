import { useEffect, useState } from 'react';
import { watchProviderSearch } from './providerSearch';
import type { ProviderResult, ProviderSearchOutcome } from './providerSearch';

type SearchState = ProviderSearchOutcome | { kind: 'loading' };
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
}: {
  state: SearchState;
  retry: () => void;
}) {
  if (state.kind === 'loading')
    return <p role="status">Searching for rooms…</p>;
  if (state.kind === 'invalid') {
    return (
      <p className="rs-status rs-status--error" role="alert">
        Check your search criteria and try again.
      </p>
    );
  }
  if (state.kind === 'unavailable') {
    return (
      <div className="discovery-search-error">
        <p className="rs-status rs-status--error" role="alert">
          Could not load rooms right now.
        </p>
        <button className="rs-button" type="button" onClick={retry}>
          Retry search
        </button>
      </div>
    );
  }
  if (state.providers.length === 0) return <p role="status">No rooms found.</p>;
  return (
    <section aria-label="Provider results">
      <p role="status">
        {state.providers.length === 1
          ? '1 provider found'
          : `${state.providers.length} providers found`}
      </p>
      <ul className="discovery-provider-list">
        {state.providers.map((provider) => (
          <li className="discovery-provider" key={provider.providerId}>
            <div>
              <h2>{provider.providerName}</h2>
              <p>{providerCategories[provider.category]}</p>
            </div>
            <div>
              <p>
                From {prices.format(provider.startingPricePerNight)} per night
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
    </section>
  );
}

export function ProviderResults({ query }: { query: string }) {
  const [state, setState] = useState<SearchState>({ kind: 'loading' });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => watchProviderSearch(query, setState), [query, attempt]);

  return (
    <ProviderSearchFeedback
      state={state}
      retry={() => {
        setState({ kind: 'loading' });
        setAttempt((value) => value + 1);
      }}
    />
  );
}
