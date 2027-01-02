import { recoveryHint } from './discoveryRequest';
import { RoomGallery } from './RoomGallery';
import { localToday } from './DateRange';
import { UpdateRoomStay, StayDates } from './StayDates';
import { invalidStayMessage, stayProblem } from './stayFeedback';
import { Amenities } from './Amenities';
import { HotelRating } from './HotelRating';
import {
  HotelPublicReviews,
  type HotelReviewClient,
} from './HotelPublicReviews';
import { sharedMarketOwner } from './destinations';
import { useEffect, useRef, useState } from 'react';
import type { PortalPageProps } from '../../app/App';
import { followPortalLink } from '../../app/navigation';
import {
  matchesPreferences,
  parseRoomListHref,
  providerRoomsHref,
  roomDetailHref,
  roomListApiUrl,
  watchRoomList,
} from './roomList';
import type { Room, RoomListOutcome } from './roomList';
import { searchHref } from './searchCriteria';
import type { SearchCriteria } from './searchCriteria';
import { roomCurrency, roomTypeLabels, StaySummary } from './RoomStaySummary';
import './searchPages.css';

export function RoomListFeedback({
  state,
  retry,
  providerId,
  criteria,
}: {
  state: RoomListOutcome | { kind: 'loading' };
  retry: () => void;
  providerId: string;
  criteria: SearchCriteria;
}) {
  switch (state.kind) {
    case 'loading':
      return <p role="status">Loading rooms…</p>;
    case 'stayUnavailable':
    case 'invalid':
      return (
        <p role="alert" className="rs-status rs-status--error">
          {invalidStayMessage(state.stayIssue) ??
            'Check the dates and room count and try again.'}
          {recoveryHint(state)}{' '}
          <a href={searchHref(criteria)}>Edit stay in Search</a>
        </p>
      );
    case 'missing':
      return (
        <p role="status">
          This provider could not be found in the selected market.
          {recoveryHint(state)}
        </p>
      );
    case 'unavailable':
      return (
        <div className="discovery-search-error">
          <p role="alert" className="rs-status rs-status--error">
            Could not load rooms right now.{recoveryHint(state)}
          </p>
          <button className="rs-button" type="button" onClick={retry}>
            Retry room list
          </button>
        </div>
      );
    case 'results':
      if (state.rooms.length === 0) {
        const flexible = providerRoomsHref(providerId, {
          ...criteria,
          checkInDate: undefined,
          checkOutDate: undefined,
        });
        return (
          <>
            <p role="status">
              {sharedMarketOwner(criteria.cityCode)
                ? 'This provider has no shared room listings.'
                : criteria.checkInDate
                  ? 'No rooms available for this stay.'
                  : 'No rooms match your request.'}
            </p>
            {!sharedMarketOwner(criteria.cityCode) &&
              criteria.checkInDate &&
              flexible && (
                <a
                  href={flexible}
                  onClick={(event) => followPortalLink(event, flexible)}
                >
                  Browse rooms without dates
                </a>
              )}
          </>
        );
      }
      const groups = new Map<string, Room[]>();
      for (const room of [...state.rooms].sort(
        (a, b) =>
          Number(matchesPreferences(b, criteria)) -
          Number(matchesPreferences(a, criteria)),
      )) {
        const key = room.branchId
          ? 'id:' + room.branchId.toLowerCase()
          : 'address:' + (room.branchAddress?.trim() ?? '');
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key)!.push(room);
      }
      return (
        <div className="room-branches">
          {Array.from(groups, ([key, rooms]) => {
            const address = rooms
              .find((r) => r.branchAddress?.trim())
              ?.branchAddress?.trim();
            return (
              <section
                key={key}
                aria-label={address || 'Rooms without a published address'}
              >
                <div className="branch-title">
                  <strong>{address || 'Address not provided'}</strong>
                  <span>
                    {import.meta.env.DEV &&
                      import.meta.env.DISCOVERY_FIXTURES &&
                      address && <small>Demo · </small>}
                    {rooms.length} {rooms.length === 1 ? 'room' : 'rooms'}
                  </span>
                </div>
                <ul className="room-options" aria-label="Room listings">
                  {rooms.map((room) => {
                    const match = matchesPreferences(room, criteria);
                    const detail = roomDetailHref(
                      providerId,
                      room.roomId,
                      criteria,
                      room.branchId,
                    );
                    return (
                      <li
                        data-match={match || undefined}
                        className="room-option"
                        key={room.roomId}
                      >
                        <RoomGallery
                          room={room}
                          cityCode={criteria.cityCode}
                          thumbnail
                        />
                        <div>
                          {match && (
                            <span className="room-match">
                              Matches your filters
                            </span>
                          )}
                          <h2>{room.roomName}</h2>
                          <p>{roomTypeLabels[room.roomType]}</p>

                          <Amenities items={room.amenities} />
                        </div>
                        <div className="room-rate">
                          <p>
                            <strong>
                              {roomCurrency.format(room.pricePerNight)}
                            </strong>{' '}
                            per night
                          </p>
                          <p>
                            {room.stockBasis === 'STAY_AVAILABILITY'
                              ? `Available for this stay: ${room.availableQuantity}`
                              : `Listed rooms: ${room.listedQuantity}`}
                          </p>
                          {detail && (
                            <a
                              className="rs-button rs-button--primary"
                              href={detail}
                              aria-label={`View details for ${room.roomName}`}
                              data-room-link={room.roomId}
                              onClick={(event) => {
                                if (
                                  !event.defaultPrevented &&
                                  event.button === 0 &&
                                  !event.ctrlKey &&
                                  !event.metaKey &&
                                  !event.shiftKey &&
                                  !event.altKey
                                ) {
                                  history.replaceState(
                                    {
                                      ...history.state,
                                      roomReturn: {
                                        from: location.href,
                                        to: event.currentTarget.href,
                                      },
                                    },
                                    '',
                                  );
                                }
                                followPortalLink(event, detail);
                              }}
                            >
                              View details
                            </a>
                          )}
                        </div>
                      </li>
                    );
                  })}
                </ul>
              </section>
            );
          })}
        </div>
      );
  }
}

function RoomList({
  providerId,
  criteria,
  reviewsClient,
}: {
  providerId: string;
  criteria: SearchCriteria;
  reviewsClient?: HotelReviewClient;
}) {
  const shared = Boolean(sharedMarketOwner(criteria.cityCode));
  const [state, setState] = useState<RoomListOutcome | { kind: 'loading' }>({
    kind: 'loading',
  });
  const [attempt, setAttempt] = useState(0);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const section = useRef<HTMLElement>(null);
  useEffect(() => {
    if (state.kind === 'loading') return;
    const saved = history.state?.roomReturn;
    if (saved?.from !== location.href) return;
    history.replaceState({ ...history.state, roomReturn: undefined }, '');
    const links =
      section.current?.querySelectorAll<HTMLAnchorElement>('a[data-room-link]');
    const target = Array.from(links ?? []).find(
      (link) => link.href === saved.to,
    );
    (target ?? headingRef.current)?.focus();
  }, [state]);
  const apiUrl = roomListApiUrl(providerId, criteria);
  useEffect(
    () => watchRoomList(apiUrl, providerId, setState),
    [apiUrl, attempt, providerId],
  );

  const search = searchHref(criteria);
  return (
    <section ref={section} className="room-page rs-stay">
      <a href={search} onClick={(event) => followPortalLink(event, search)}>
        Search in {criteria.city}
      </a>
      <header className="room-heading">
        <div>
          <h1 ref={headingRef} tabIndex={-1}>
            {state.kind === 'results' ? state.providerName : 'Rooms'}
          </h1>
          <StaySummary stay={criteria} catalogueOnly={shared} />
        </div>
        {state.kind === 'results' && !shared && (
          <StayDates
            stay={criteria}
            providerId={providerId}
            name={state.providerName}
          />
        )}
      </header>
      {state.kind === 'results' && state.rating && (
        <HotelRating rating={state.rating} />
      )}
      {state.kind === 'results' && state.rooms.length > 0 && (
        <p>
          {shared
            ? 'Shared room listings show indicative prices and listed stock. Booking for shared listings is not available here yet.'
            : criteria.checkInDate
              ? 'Final price and availability are confirmed at checkout.'
              : 'Prices are per night. Choose dates to check availability.'}
        </p>
      )}
      <RoomListFeedback
        state={state}
        providerId={providerId}
        criteria={criteria}
        retry={() => {
          headingRef.current?.focus();
          setState({ kind: 'loading' });
          setAttempt((current) => current + 1);
        }}
      />
      {state.kind === 'results' && reviewsClient && (
        <HotelPublicReviews
          client={reviewsClient}
          providerId={providerId}
          cityCode={criteria.cityCode}
        />
      )}
    </section>
  );
}

// The normal route has no public review client until the browser contract is adopted.
export function ProviderRoomsPage({
  href,
  reviewsClient,
}: PortalPageProps & { reviewsClient?: HotelReviewClient }) {
  const selection = parseRoomListHref(href);
  const problem = selection && stayProblem(selection.criteria);
  if (selection && problem)
    return <UpdateRoomStay {...selection} problem={problem} />;
  if (
    selection?.criteria.checkInDate &&
    !sharedMarketOwner(selection.criteria.cityCode) &&
    selection.criteria.checkInDate < localToday(selection.criteria.cityCode)
  )
    return <UpdateRoomStay {...selection} />;
  if (selection)
    return <RoomList key={href} {...selection} reviewsClient={reviewsClient} />;
  return (
    <section className="portal-page">
      <h1>Invalid room list link</h1>
      <p>Open a provider from Search to see its rooms.</p>
      <a href="/search" onClick={(event) => followPortalLink(event, '/search')}>
        Go to Search
      </a>
    </section>
  );
}
