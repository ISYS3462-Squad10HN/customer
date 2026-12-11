import { useEffect, useState } from 'react';
import type { PortalPageProps } from '../../app/App';
import { followPortalLink } from '../../app/navigation';
import { parseRoomListHref, roomListApiUrl, watchRoomList } from './roomList';
import type { RoomListOutcome } from './roomList';
import { searchHref } from './searchCriteria';
import type { SearchCriteria } from './searchCriteria';
import './searchPages.css';

const dateFormat = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium',
  timeZone: 'UTC',
});
const currency = new Intl.NumberFormat('en-US', {
  style: 'currency',
  currency: 'USD',
  currencyDisplay: 'code',
});
const typeLabels = {
  BUNK_BED: 'Bunk bed',
  SINGLE_TWIN_BED: 'Single/twin bed',
  DOUBLE_BED: 'Double bed',
};

function StaySummary({ stay }: { stay: SearchCriteria }) {
  const guests = [
    stay.adults === undefined
      ? null
      : `${stay.adults} ${stay.adults === 1 ? 'adult' : 'adults'}`,
    stay.children === undefined
      ? null
      : `${stay.children} ${stay.children === 1 ? 'child' : 'children'}`,
    stay.roomQuantity === undefined
      ? null
      : `${stay.roomQuantity} ${stay.roomQuantity === 1 ? 'room' : 'rooms'}`,
  ].filter(Boolean);

  return (
    <>
      <p>
        {stay.city}, {stay.country}
      </p>
      {stay.checkInDate && stay.checkOutDate && (
        <p>
          <time dateTime={stay.checkInDate}>
            {dateFormat.format(new Date(stay.checkInDate))}
          </time>
          {' to '}
          <time dateTime={stay.checkOutDate}>
            {dateFormat.format(new Date(stay.checkOutDate))}
          </time>
        </p>
      )}
      {guests.length > 0 && <p>{guests.join(' · ')}</p>}
    </>
  );
}

export function RoomListFeedback({
  state,
  retry,
}: {
  state: RoomListOutcome | { kind: 'loading' };
  retry: () => void;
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
          {state.rooms.map((room) => (
            <li className="discovery-provider" key={room.roomId}>
              <div>
                <h2>{room.roomName}</h2>
                <p>{typeLabels[room.roomType]}</p>
              </div>
              <div>
                <p>{currency.format(room.pricePerNight)} per night</p>
                <p>
                  {room.stockBasis === 'STAY_AVAILABILITY'
                    ? `Available for this stay: ${room.availableQuantity}`
                    : `Listed rooms: ${room.listedQuantity}`}
                </p>
              </div>
            </li>
          ))}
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
