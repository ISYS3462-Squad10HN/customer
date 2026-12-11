import { useEffect, useState } from 'react';
import type { PortalPageProps } from '../../app/App';
import { followPortalLink } from '../../app/navigation';
import {
  parseRoomDetailHref,
  providerRoomsHref,
  roomCheckoutHref,
  watchRoomSelection,
} from './roomList';
import type { Room, RoomDetailOutcome, RoomSelection } from './roomList';
import { roomCurrency, roomTypeLabels, StaySummary } from './RoomStaySummary';
import { searchHref } from './searchCriteria';
import './searchPages.css';

const amenityLabels = {
  FREE_WIFI: 'Wi-Fi',
  KITCHEN: 'Kitchen',
  WASHING_MACHINE: 'Washing machine',
  PETS_ALLOWED: 'Pets allowed',
};

function Availability({ room, requested }: { room: Room; requested: number }) {
  if (room.stockBasis === 'CATALOGUE') {
    return (
      <p>
        Listed rooms: {room.listedQuantity}. Choose dates to check availability.
      </p>
    );
  }
  if (room.availableQuantity === 0)
    return <p role="status">This room is no longer available for your stay.</p>;
  if (room.availableQuantity < requested) {
    return (
      <p role="status">
        Only {room.availableQuantity} available for the {requested} rooms
        requested.
      </p>
    );
  }
  return <p>Available for this stay: {room.availableQuantity}</p>;
}

export function RoomDetailFeedback({
  state,
  selection,
  retry,
}: {
  state: RoomDetailOutcome | { kind: 'loading' };
  selection: RoomSelection;
  retry: () => void;
}) {
  switch (state.kind) {
    case 'loading':
      return <p role="status">Loading room details…</p>;
    case 'invalid':
      return (
        <p className="rs-status rs-status--error" role="alert">
          Check the room link and stay dates.
        </p>
      );
    case 'missing':
      return (
        <p role="status">
          This room could not be found for the selected provider and market.
        </p>
      );
    case 'unavailable':
      return (
        <div className="discovery-search-error">
          <p className="rs-status rs-status--error" role="alert">
            Could not load room details right now.
          </p>
          <button className="rs-button" type="button" onClick={retry}>
            Retry room details
          </button>
        </div>
      );
    case 'detail': {
      const { room } = state;
      const requested = selection.criteria.roomQuantity ?? 1;
      const checkout = roomCheckoutHref(selection);
      const search = searchHref(selection.criteria);
      const canContinue =
        room.stockBasis === 'CATALOGUE' || room.availableQuantity >= requested;
      return (
        <>
          <p>{roomTypeLabels[room.roomType]}</p>
          {room.amenities.length > 0 && (
            <p>
              {room.amenities
                .map((amenity) => amenityLabels[amenity])
                .join(' · ')}
            </p>
          )}
          <p>{roomCurrency.format(room.pricePerNight)} per night</p>
          <Availability room={room} requested={requested} />
          <p>Final price and availability are confirmed at checkout.</p>
          {canContinue && (
            <p>
              {checkout ? (
                <a
                  href={checkout}
                  onClick={(event) => followPortalLink(event, checkout)}
                >
                  Continue to checkout
                </a>
              ) : (
                <a
                  href={search}
                  onClick={(event) => followPortalLink(event, search)}
                >
                  Complete stay details in Search
                </a>
              )}
            </p>
          )}
        </>
      );
    }
  }
}

function RoomDetails({ selection }: { selection: RoomSelection }) {
  const { providerId, criteria } = selection;
  const [state, setState] = useState<RoomDetailOutcome | { kind: 'loading' }>({
    kind: 'loading',
  });
  const [providerName, setProviderName] = useState<string>();
  const [attempt, setAttempt] = useState(0);
  useEffect(
    () => watchRoomSelection(selection, setState, setProviderName),
    [attempt, selection],
  );

  const list = providerRoomsHref(providerId, criteria) ?? '/search';
  return (
    <section className="portal-page">
      <h1>{state.kind === 'detail' ? state.room.roomName : 'Room details'}</h1>
      {providerName && <p>{providerName}</p>}
      <StaySummary stay={criteria} />
      <RoomDetailFeedback
        state={state}
        selection={selection}
        retry={() => {
          setState({ kind: 'loading' });
          setAttempt((current) => current + 1);
        }}
      />
      <p>
        <a href={list} onClick={(event) => followPortalLink(event, list)}>
          Back to provider rooms
        </a>
      </p>
    </section>
  );
}

export function RoomDetailsPage({ href }: PortalPageProps) {
  const selection = parseRoomDetailHref(href);
  if (selection) return <RoomDetails key={href} selection={selection} />;
  return (
    <section className="portal-page">
      <h1>Invalid room link</h1>
      <p>Open a room from its provider’s room list.</p>
      <a href="/search" onClick={(event) => followPortalLink(event, '/search')}>
        Go to Search
      </a>
    </section>
  );
}
