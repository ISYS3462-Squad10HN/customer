import { useEffect, useState } from 'react';
import type { PortalPageProps } from '../../app/App';
import { followPortalLink } from '../../app/navigation';
import {
  parseRoomListHref,
  roomDetailHref,
  roomListApiUrl,
  watchRoomList,
} from './roomList';
import type { RoomListOutcome } from './roomList';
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
      if (state.rooms.length === 0)
        return <p role="status">No rooms available for this stay.</p>;
      return (
        <ul className="discovery-provider-list" aria-label="Room listings">
          {state.rooms.map((room) => {
            const detail = roomDetailHref(providerId, room.roomId, criteria);
            return (
              <li className="discovery-provider" key={room.roomId}>
                <div>
                  <h2>{room.roomName}</h2>
                  <p>{roomTypeLabels[room.roomType]}</p>
                </div>
                <div className="discovery-provider__summary">
                  <p>{roomCurrency.format(room.pricePerNight)} per night</p>
                  <p>
                    {room.stockBasis === 'STAY_AVAILABILITY'
                      ? `Available for this stay: ${room.availableQuantity}`
                      : `Listed rooms: ${room.listedQuantity}`}
                  </p>
                  {detail && (
                    <a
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
  const [state, setState] = useState<RoomListOutcome | { kind: 'loading' }>({
    kind: 'loading',
  });
  const [attempt, setAttempt] = useState(0);
  const apiUrl = roomListApiUrl(providerId, criteria);
  useEffect(
    () => watchRoomList(apiUrl, providerId, setState),
    [apiUrl, attempt, providerId],
  );

  const search = searchHref(criteria);
  return (
    <section className="portal-page">
      <h1>{state.kind === 'results' ? state.providerName : 'Rooms'}</h1>
      <StaySummary stay={criteria} />
      {state.kind === 'results' && state.rooms.length > 0 && (
        <p>
          {criteria.checkInDate
            ? 'Final price and availability are confirmed at checkout.'
            : 'Choose dates in Search to check availability for your stay.'}
        </p>
      )}
      <RoomListFeedback
        state={state}
        providerId={providerId}
        criteria={criteria}
        retry={() => {
          setState({ kind: 'loading' });
          setAttempt((current) => current + 1);
        }}
      />
      <p>
        <a href={search} onClick={(event) => followPortalLink(event, search)}>
          Search with these stay details
        </a>
      </p>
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
