import { RoomGallery } from './RoomGallery';
import { StayDates } from './StayDates';
import { Amenities } from './Amenities';
import { useRef, useState } from 'react';
import { marketFor } from './destinations';
import {
  appendPage,
  usePagedResults,
} from '../../shared/headless/usePagedResults';
import type { PortalPageProps } from '../../app/App';
import { followPortalLink } from '../../app/navigation';
import {
  parseRoomListHref,
  providerRoomsHref,
  roomDetailHref,
  roomListApiUrl,
  fetchRoomList,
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
    case 'expired':
    case 'invalid':
      return (
        <p role="alert" className="rs-status rs-status--error">
          Check the dates and room count and try again.
        </p>
      );
    case 'missing':
      return (
        <p role="status">
          This provider could not be found in the selected market.
        </p>
      );
    case 'unavailable':
      return (
        <div className="discovery-search-error">
          <p role="alert" className="rs-status rs-status--error">
            Could not load rooms right now.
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
              {criteria.checkInDate &&
              !marketFor(criteria.cityCode)?.sourceSquadId
                ? 'No rooms available for this stay.'
                : 'No rooms match your request.'}
            </p>
            {criteria.checkInDate &&
              flexible &&
              !marketFor(criteria.cityCode)?.sourceSquadId && (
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
      return (
        <ul className="room-options" aria-label="Room listings">
          {state.rooms.map((room) => {
            const detail = roomDetailHref(
              providerId,
              room.roomId,
              room.sourceSquadId
                ? { ...criteria, branchId: room.branchId }
                : criteria,
            );
            return (
              <li className="room-option" key={room.roomId}>
                <RoomGallery room={room} thumbnail />
                <div>
                  <h2>{room.roomName}</h2>
                  <p>{roomTypeLabels[room.roomType]}</p>
                  {room.branchName && <strong>{room.branchName}</strong>}
                  {room.branchAddress && <p>{room.branchAddress}</p>}
                  <Amenities items={room.amenities} />
                </div>
                <div className="room-rate">
                  <p>
                    <strong>{roomCurrency.format(room.pricePerNight)}</strong>{' '}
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
                      onClick={(event) => followPortalLink(event, detail)}
                    >
                      View details
                    </a>
                  )}
                </div>
              </li>
            );
          })}
        </ul>
      );
  }
}

function RoomList({
  providerId,
  criteria,
}: {
  providerId: string;
  criteria: SearchCriteria;
}) {
  const headingRef = useRef<HTMLHeadingElement>(null);
  const [name, setName] = useState('');
  const apiUrl = roomListApiUrl(providerId, criteria);
  const partner = marketFor(criteria.cityCode)?.sourceSquadId;
  const page = usePagedResults<
    Room,
    string,
    'expired' | 'invalid' | 'missing' | 'unavailable'
  >({
    query: apiUrl,
    source: fetchRoomList,
    async load(cursor, signal) {
      const url =
        cursor === null
          ? apiUrl
          : apiUrl + '&' + new URLSearchParams({ cursor });
      const result = await fetchRoomList(url, providerId, signal);
      if (result.kind !== 'results') throw new Error(result.kind);
      if (!signal.aborted && cursor === null) setName(result.providerName);
      return { items: result.rooms, nextCursor: result.nextCursor ?? null };
    },
    merge(previous, incoming, cursor, seen) {
      return appendPage(
        previous,
        incoming,
        cursor,
        seen,
        (room) => room.roomId,
        () => new Error('expired'),
      );
    },
    failure(error) {
      if (
        error instanceof Error &&
        (error.message === 'expired' ||
          error.message === 'invalid' ||
          error.message === 'missing')
      )
        return error.message;
      return 'unavailable';
    },
  });
  const continuing =
    page.requestedCursor !== null &&
    page.error !== 'invalid' &&
    page.error !== 'missing';
  const state: RoomListOutcome | { kind: 'loading' } =
    !continuing && (page.loading || page.error)
      ? { kind: page.error ?? 'loading' }
      : { kind: 'results', providerName: name, rooms: page.items };
  const search = searchHref(criteria);
  return (
    <section className="room-page rs-stay">
      <a href={search} onClick={(event) => followPortalLink(event, search)}>
        Search in {criteria.city}
      </a>
      <header className="room-heading">
        <div>
          <h1 ref={headingRef} tabIndex={-1}>
            {state.kind === 'results' ? state.providerName : 'Rooms'}
          </h1>
          <StaySummary stay={criteria} />
        </div>
        {state.kind === 'results' && !partner && (
          <StayDates
            stay={criteria}
            providerId={providerId}
            name={state.providerName}
          />
        )}
      </header>
      {state.kind === 'results' && state.rooms.length > 0 && (
        <p>
          {partner
            ? 'Listed rooms only. Availability has not been checked.'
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
          page.refresh();
        }}
      />
      {continuing && page.error && (
        <p role="alert">
          {page.error === 'unavailable'
            ? 'Could not load more rooms.'
            : 'This room list has changed.'}
        </p>
      )}
      {state.kind === 'results' && (page.hasMore || continuing) && (
        <p role="status">{page.items.length} rooms shown</p>
      )}
      {state.kind === 'results' &&
        (page.hasMore || page.loadingMore || (continuing && page.error)) && (
          <button
            type="button"
            className="rs-button"
            disabled={page.loadingMore}
            onClick={
              page.error
                ? page.error === 'unavailable'
                  ? page.retry
                  : page.refresh
                : page.loadMore
            }
          >
            {page.loadingMore
              ? 'Loading more rooms…'
              : page.error
                ? page.error === 'unavailable'
                  ? 'Retry more rooms'
                  : 'Restart room list'
                : 'Load more rooms'}
          </button>
        )}
    </section>
  );
}

export function ProviderRoomsPage({ href }: PortalPageProps) {
  const selection = parseRoomListHref(href);
  if (selection) return <RoomList key={href} {...selection} />;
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
