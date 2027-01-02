import { recoveryHint } from './discoveryRequest';
import { invalidStayMessage } from './stayFeedback';
import { LoadingStatus } from '../../shared/ui/StateView';
import '../../shared/ui/states.css';
import { useEffect, useRef, useState } from 'react';
import { followPortalLink } from '../../app/navigation';
import { StayDates } from './StayDates';
import { Amenities } from './Amenities';
import { filterLabels } from './filterCriteria';
import { providerRoomsHref } from './roomList';
import {
  featuredCities,
  marketFor,
  registeredSharedMarketOwner,
} from './destinations';
import { RatingValue } from './HotelRating';
import { searchHref, searchParams } from './searchCriteria';
import type { SearchCriteria, StayCriteria } from './searchCriteria';
import type { ProviderResult } from './providerSearch';
import { useProviderPaging } from './providerPaging';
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

const gardenHotels = new Set([
  'JP-KYO',
  'JP-OSA',
  'JP-SPK',
  'JP-FUK',
  'JP-NRA',
  'KR-PUS',
  'KR-ICN',
  'KR-TAE',
  'KR-CJU',
]);

export function ProviderPhoto({
  provider,
  cityCode,
  eager,
}: {
  provider: ProviderResult;
  cityCode: string;
  eager: boolean;
}) {
  const [failed, setFailed] = useState(false);
  if (failed || !import.meta.env.DISCOVERY_FIXTURES) return null;
  // Keep fixture art attached to the same provider across filtering and paging.
  const ids = [
    '01a1f640-bc00-7cf6-bcad-121d5cd73071',
    '01a1f640-bc00-7cf6-bcad-121d5cd73070',
  ];
  const index = provider.providerId.startsWith('00000000-0000-0000-0000-')
    ? Number.parseInt(provider.providerId.slice(-12), 16) + 2
    : ids.indexOf(provider.providerId) + 1;
  const samples = {
    HOTEL: gardenHotels.has(cityCode) ? cityCode : 'stay-6',
    HOMESTAY: 'stay-7',
    MOTEL_HOSTEL: 'stay-12',
    RESORT: 'stay-4',
  };
  const file =
    cityCode === 'JP-TYO' && index > 0 && index <= 12
      ? 'stay-' + index
      : samples[provider.category];

  return (
    <div className="property-photo">
      <img
        onError={() => setFailed(true)}
        loading={eager ? 'eager' : 'lazy'}
        alt=""
        width="352"
        height="344"
        src={'/src/features/discovery/fixtures/' + file + '.webp'}
      />
      <small>Demo image</small>
    </div>
  );
}

// Store only a position in this history entry. Rebuild pages using fresh cursors on Back.
type SearchPosition = { id: string; pages: number; top: number };

function savedPosition(): SearchPosition | undefined {
  if (typeof window === 'undefined') return;
  const saved = window.history.state?.discoveryPosition;
  if (
    saved?.href === window.location.href &&
    Number.isSafeInteger(saved.pages) &&
    saved.pages > 0 &&
    Number.isFinite(saved.top) &&
    typeof saved.id === 'string'
  )
    return saved;
  return undefined;
}

/** One line of a placeholder card. The text is invisible and keeps the line's height,
 *  and the shimmer over it is the bar. Inside a photo it fills the frame instead. */
function Line({ children }: { children?: string }) {
  return <span className="rs-skeleton__line">{children}</span>;
}

export function ProviderSearchFeedback({
  state,
  retry,
  loadMore,
  stay,
  changeDestination,
  loadingMore = false,
}: {
  state: SearchView;
  retry: () => void;
  loadMore: () => void;
  stay: StayCriteria;
  changeDestination?: () => void;
  loadingMore?: boolean;
}) {
  const failure =
    state.kind === 'results'
      ? state.pageFailure
      : state.kind === 'loading'
        ? undefined
        : state;
  const deadline = failure?.retryAt;
  const [now, setNow] = useState(() => Date.now());
  const limited = deadline !== undefined && deadline > now;
  useEffect(() => {
    if (!limited) return;
    const timer = setTimeout(
      () => setNow(Date.now()),
      Math.min(2147483647, Math.max(0, deadline - Date.now())),
    );
    return () => clearTimeout(timer);
  }, [deadline, limited, now]);
  const invalidMessage =
    invalidStayMessage(failure?.stayIssue) ??
    (failure?.invalidField === 'cityCode'
      ? 'Choose a valid destination and search again.'
      : 'Check your search criteria and try again.');
  const destinationAction =
    failure?.invalidField === 'cityCode' && changeDestination ? (
      <button className="rs-button" type="button" onClick={changeDestination}>
        Change destination
      </button>
    ) : null;
  const retryHint = limited
    ? ' Too many requests. You can retry once the button is available.'
    : '';
  const retrying = useRef(false);
  const firstNewHeading = useRef<HTMLHeadingElement>(null);
  const resultsStatus = useRef<HTMLParagraphElement>(null);
  const [position] = useState(savedPosition);
  const selected = useRef<HTMLLIElement>(null);
  const restoring = useRef(Boolean(position));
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
    if (!restoring.current && focusTarget !== null)
      (firstNewHeading.current ?? resultsStatus.current)?.focus();
  }, [focusTarget]);
  useEffect(() => {
    if (
      !restoring.current ||
      !position ||
      state.kind === 'loading' ||
      loadingMore
    )
      return;
    if (
      state.kind === 'results' &&
      state.pages < position.pages &&
      state.continuation === 'ready' &&
      state.nextCursor
    ) {
      loadMore();
      return;
    }
    const card = selected.current;
    if (card) {
      card.querySelector('a')?.focus({ preventScroll: true });
      window.scrollBy({
        top: card.getBoundingClientRect().top - position.top,
        behavior: 'instant',
      });
    } else resultsStatus.current?.focus();
    restoring.current = false;
  }, [position, state, loadingMore, loadMore]);

  if (state.kind === 'loading')
    return (
      <div className="search-loading">
        <p role="status" tabIndex={-1} ref={resultsStatus}>
          Searching for rooms…
        </p>
        {/* Each placeholder is a result card whose text is invisible, so the card's own
            type and spacing place every bar at every width. */}
        <ul
          className="discovery-provider-list"
          aria-busy="true"
          aria-hidden="true"
        >
          {[0, 1, 2].map((card) => (
            <li
              key={card}
              className="discovery-provider discovery-provider--skeleton"
            >
              {import.meta.env.DISCOVERY_FIXTURES && (
                <div className="property-photo">
                  <Line />
                </div>
              )}
              <div className="property-info">
                <p className="property-place">
                  <Line>Hotel · Tokyo</Line>
                </p>
                <h2>
                  <Line>Garden Court Hotel</Line>
                </h2>
                <p className="property-types">
                  <Line>Double bed · Twin</Line>
                </p>
                <ul className="stay-amenities">
                  {(['FREE_WIFI', 'KITCHEN'] as const).map((amenity) => (
                    <li key={amenity} data-amenity={amenity}>
                      <Line>{filterLabels[amenity]}</Line>
                    </li>
                  ))}
                </ul>
              </div>
              <div className="discovery-provider__summary">
                <p>
                  <Line>From</Line>{' '}
                  <strong>
                    <Line>{prices.format(148)}</Line>
                  </strong>{' '}
                  <Line>per night</Line>
                </p>
                {/* A dated result adds a room count and drops the date picker. */}
                {stay.checkInDate && (
                  <p>
                    <Line>3 rooms available</Line>
                  </p>
                )}
                <div className="provider-actions">
                  <a>
                    <Line>View rooms</Line>
                  </a>
                  {!stay.checkInDate && (
                    <a className="rs-button date-action rs-button--primary">
                      <Line>Choose dates</Line>
                    </a>
                  )}
                </div>
              </div>
            </li>
          ))}
        </ul>
      </div>
    );
  if (state.kind === 'invalid') {
    return (
      <div className="discovery-search-error">
        <p
          ref={resultsStatus}
          tabIndex={-1}
          className="rs-status rs-status--error"
          role="alert"
        >
          {invalidMessage}
          {recoveryHint(state)}
        </p>
        {destinationAction}
      </div>
    );
  }
  if (state.kind === 'unavailable' && state.disconnected)
    return (
      <p role="status" tabIndex={-1} ref={resultsStatus} className="rs-status">
        Listings for {marketFor(stay.cityCode)?.city ?? 'this destination'} are
        not connected yet. Your search details are still here.
      </p>
    );
  if (state.kind === 'unavailable') {
    return (
      <div className="discovery-search-error">
        <p
          ref={resultsStatus}
          tabIndex={-1}
          className="rs-status rs-status--error"
          role="alert"
        >
          Could not load rooms right now.{retryHint}
          {recoveryHint(state)}
        </p>
        <button
          className="rs-button"
          type="button"
          onClick={restart}
          disabled={limited}
        >
          Retry search
        </button>
      </div>
    );
  }
  if (state.providers.length === 0)
    return (
      <section className="rs-state rs-state--empty">
        <p
          className="rs-state__title"
          role="status"
          tabIndex={-1}
          ref={resultsStatus}
        >
          No rooms found. Try different dates or fewer filters.
        </p>
        <a className="rs-button rs-button--primary" href="/search">
          Start a new search
        </a>
      </section>
    );
  return (
    <section aria-label="Provider results">
      <p role="status" ref={resultsStatus} tabIndex={-1}>
        {state.providers.length}{' '}
        {state.providers.length === 1 ? 'provider' : 'providers'}{' '}
        {state.nextCursor ? 'shown' : 'found'}
      </p>
      <ul className="discovery-provider-list">
        {state.providers.map((provider, index) => (
          <li
            className="discovery-provider"
            key={provider.providerId}
            data-returning={position?.id === provider.providerId || undefined}
            ref={position?.id === provider.providerId ? selected : undefined}
            onClickCapture={(event) => {
              if (
                !(event.target instanceof Element) ||
                !event.target.closest('a,button[aria-haspopup="dialog"]')
              )
                return;
              const discoveryPosition = {
                id: provider.providerId,
                pages: state.pages,
                href: window.location.href,
                top: event.currentTarget.getBoundingClientRect().top,
              };
              window.history.replaceState(
                { ...window.history.state, discoveryPosition },
                '',
              );
            }}
          >
            <ProviderPhoto
              provider={provider}
              cityCode={stay.cityCode}
              eager={index === 0 || provider.providerId === position?.id}
            />
            <div className="property-info">
              <p className="property-place">
                {providerCategories[provider.category]}
                {provider.city && ' · ' + provider.city}
              </p>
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
              {provider.offeredRoomTypes?.length ? (
                <p className="property-types">
                  {provider.offeredRoomTypes
                    .map((type) => filterLabels[type])
                    .join(' · ')}
                </p>
              ) : null}
              <Amenities items={provider.amenities} />
              {provider.rating && (
                <p className="provider-rating">
                  <RatingValue rating={provider.rating} />
                </p>
              )}
            </div>
            <div className="discovery-provider__summary">
              <p>
                From{' '}
                <strong>{prices.format(provider.startingPricePerNight)}</strong>{' '}
                per night
              </p>
              {provider.stockBasis === 'CATALOGUE' ? (
                <>
                  <p>
                    {provider.listedRoomCount}{' '}
                    {provider.listedRoomCount === 1 ? 'room' : 'rooms'} listed.{' '}
                    {provider.sourceSquadId != null
                      ? 'Booking for shared listings is not available here yet.'
                      : 'Choose dates to check availability.'}
                  </p>
                  {provider.sourceSquadId == null ? (
                    <div className="provider-actions">
                      <RoomListLink provider={provider} stay={stay} />
                      <StayDates
                        stay={stay}
                        providerId={provider.providerId}
                        name={provider.providerName}
                      />
                    </div>
                  ) : (
                    provider.sourceSquadId ===
                      registeredSharedMarketOwner(stay.cityCode) && (
                      <div className="provider-actions">
                        <RoomListLink provider={provider} stay={stay} />
                      </div>
                    )
                  )}
                </>
              ) : (
                <>
                  {stay.checkInDate && (
                    <p>
                      {provider.totalAvailableRooms}{' '}
                      {provider.totalAvailableRooms === 1 ? 'room' : 'rooms'}{' '}
                      available
                    </p>
                  )}
                  <div className="provider-actions">
                    <RoomListLink provider={provider} stay={stay} />
                    {!stay.checkInDate && (
                      <StayDates
                        stay={stay}
                        providerId={provider.providerId}
                        name={provider.providerName}
                      />
                    )}
                  </div>
                </>
              )}
            </div>
          </li>
        ))}
      </ul>
      {state.continuation === 'expired' ? (
        <div className="discovery-search-error">
          <p className="rs-status rs-status--error" role="alert">
            These results can no longer be continued.
            {state.pageFailure && recoveryHint(state.pageFailure)}
          </p>
          <button
            className="rs-button"
            type="button"
            onClick={restart}
            disabled={limited}
          >
            Start search again
          </button>
        </div>
      ) : state.pageFailure?.disconnected ? (
        <p role="status">
          The catalogue is disconnected. Only the rooms already loaded are
          shown.
        </p>
      ) : state.pageFailure?.kind === 'invalid' ? (
        <div className="discovery-search-error">
          <p role="alert">
            {invalidMessage}
            {recoveryHint(state.pageFailure)}
          </p>
          {destinationAction}
        </div>
      ) : (
        state.nextCursor !== null && (
          <div className="discovery-search-error">
            {state.continuation === 'failed' && (
              <p className="rs-status rs-status--error" role="alert">
                Could not load more rooms.{retryHint}
                {state.pageFailure && recoveryHint(state.pageFailure)}
              </p>
            )}
            {/* The longest label reserves the width, with room for the ring, so
                nothing moves between idle, pending and a retry. */}
            <button
              className="rs-button rs-morph-hold"
              type="button"
              disabled={limited}
              aria-disabled={loadingMore || limited || undefined}
              data-morph-alt="Retry loading more"
              onClick={loadMore}
            >
              <span
                className="rs-pending-label"
                data-pending={loadingMore || undefined}
              >
                {loadingMore
                  ? 'Loading more…'
                  : state.continuation === 'failed'
                    ? 'Retry loading more'
                    : 'Load more'}
              </span>
            </button>
          </div>
        )
      )}
      <LoadingStatus loading={loadingMore} label="Loading more providers…" />
    </section>
  );
}

function RoomListLink({
  provider,
  stay,
}: {
  provider: ProviderResult;
  stay: StayCriteria;
}) {
  const href = providerRoomsHref(provider.providerId, stay);
  if (!href) return null;
  return (
    <a
      href={href}
      aria-label={`View rooms at ${provider.providerName}`}
      onClick={(event) => followPortalLink(event, href)}
    >
      View rooms
    </a>
  );
}

export function ProviderResults({
  criteria,
  changeDestination,
}: {
  criteria: SearchCriteria;
  changeDestination: () => void;
}) {
  const query = searchParams(criteria).toString();
  const { view, retry, loadMore, loadingMore } = useProviderPaging(query);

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
      stay={criteria}
      retry={retry}
      loadMore={loadMore}
      changeDestination={changeDestination}
      loadingMore={loadingMore}
    />
  );
}
