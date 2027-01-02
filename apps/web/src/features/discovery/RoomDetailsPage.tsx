import { RoomLocation } from './RoomLocation';
import { registeredSharedMarketOwner, sharedMarketOwner } from './destinations';
import { recoveryHint } from './discoveryRequest';
import { RoomGallery } from './RoomGallery';
import { localToday } from './DateRange';
import { UpdateRoomStay, StayDates } from './StayDates';
import { invalidStayMessage, stayProblem } from './stayFeedback';
import { Amenities } from './Amenities';
import { useEffect, useRef, useState } from 'react';
import type { PortalPageProps } from '../../app/App';
import { followPortalLink } from '../../app/navigation';
import {
  matchesPreferences,
  parseRoomDetailHref,
  partnerRoomCheckoutHref,
  providerRoomsHref,
  roomCheckoutHref,
  watchRoomSelection,
} from './roomList';
import type { Room, RoomDetailOutcome, RoomSelection } from './roomList';
import { roomCurrency, roomTypeLabels, StaySummary } from './RoomStaySummary';
import { searchHref } from './searchCriteria';
import './searchPages.css';
import { MoreStays } from './MoreStays';

const policyPercentage = new Intl.NumberFormat('en-US', {
  maximumFractionDigits: 2,
});

function formatPolicyPercentage(percentage: number): string {
  const formatted = policyPercentage.format(percentage);
  if (formatted === '0' && percentage > 0) return 'less than 0.01%';
  if (formatted === '100' && percentage < 100) return 'less than 100%';
  return `${formatted}%`;
}

function Availability({
  room,
  requested,
  shared,
}: {
  room: Room;
  requested: number;
  shared: boolean;
}) {
  if (room.stockBasis === 'CATALOGUE') {
    return (
      <p>
        Listed rooms: {room.listedQuantity}.
        {!shared && ' Choose dates to check availability.'}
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
  partnerCheckoutReady = false,
}: {
  state: RoomDetailOutcome | { kind: 'loading' };
  selection: RoomSelection;
  retry: () => void;
  partnerCheckoutReady?: boolean;
}) {
  const { criteria } = selection;
  const search = searchHref(criteria);
  const shared = Boolean(sharedMarketOwner(criteria.cityCode));
  switch (state.kind) {
    case 'loading':
      return <p role="status">Loading room details…</p>;
    case 'stayUnavailable':
    case 'invalid':
      return (
        <p className="rs-status rs-status--error" role="alert">
          {state.kind === 'stayUnavailable'
            ? 'This room cannot accommodate your selected stay.'
            : (invalidStayMessage(state.stayIssue) ??
              'Check the room link and stay dates.')}
          {recoveryHint(state)}{' '}
          <a href={searchHref(selection.criteria)}>Edit stay in Search</a>
        </p>
      );
    case 'branchChanged':
      return (
        <p className="rs-status rs-status--error" role="alert">
          This room no longer matches the selected branch. Return to the
          provider’s rooms to check its location.
        </p>
      );
    case 'missing':
      return (
        <p role="status">
          This room could not be found for the selected provider and market.
          {recoveryHint(state)}
          {shared && (
            <>
              {' '}
              <a href={search}>Find another room in Search</a>
            </>
          )}
        </p>
      );
    case 'unavailable':
      return (
        <div className="discovery-search-error">
          <p className="rs-status rs-status--error" role="alert">
            Could not load room details right now.{recoveryHint(state)}
          </p>
          <button className="rs-button" type="button" onClick={retry}>
            Retry room details
          </button>
        </div>
      );
    case 'detail': {
      const { room } = state;
      const requested = selection.criteria.roomQuantity ?? 1;
      const partnerCheckout =
        shared &&
        partnerCheckoutReady &&
        (!criteria.checkInDate ||
          criteria.checkInDate >= localToday(criteria.cityCode))
          ? partnerRoomCheckoutHref(selection, room)
          : undefined;
      const checkout = shared ? partnerCheckout : roomCheckoutHref(selection);
      const canContinue =
        !shared &&
        room.stockBasis === 'STAY_AVAILABILITY' &&
        room.availableQuantity >= requested;
      const policy =
        canContinue &&
        (selection.criteria.country === 'JP' ||
          selection.criteria.country === 'KR')
          ? room.discountPolicy
          : null;
      return (
        <div className="room-detail">
          <RoomGallery room={room} cityCode={selection.criteria.cityCode} />
          <div
            className="room-booking"
            data-match={
              matchesPreferences(room, selection.criteria) || undefined
            }
          >
            {matchesPreferences(room, selection.criteria) && (
              <span className="room-match">Matches your filters</span>
            )}
            <h2>{roomTypeLabels[room.roomType]}</h2>
            {room.branchAddress?.trim() && (
              <a className="jump-location" href="#room-location">
                View location ↓
              </a>
            )}
            <Amenities items={room.amenities} />
            <p className="room-price">
              <strong>{roomCurrency.format(room.pricePerNight)}</strong> per
              night
            </p>
            {canContinue &&
              selection.criteria.checkInDate &&
              selection.criteria.checkOutDate && (
                <StayEstimate
                  price={room.pricePerNight}
                  count={requested}
                  start={selection.criteria.checkInDate}
                  end={selection.criteria.checkOutDate}
                />
              )}
            <Availability room={room} requested={requested} shared={shared} />
            <p>
              {shared ? (
                partnerCheckoutReady ? (
                  'The provider confirms the price and availability for your stay.'
                ) : (
                  'Booking for shared listings is not available here yet.'
                )
              ) : policy ? (
                <>
                  <strong>
                    Premium offer:{' '}
                    {formatPolicyPercentage(policy.discountPercentage)} off for
                    eligible members
                  </strong>
                  {policy.packageName.trim()
                    ? ` (${policy.packageName.trim()})`
                    : ''}
                  . The quote confirms eligibility and the final price.
                </>
              ) : (
                'Final price and availability are confirmed at checkout.'
              )}
            </p>
            {!shared && (
              <StayDates
                stay={selection.criteria}
                providerId={selection.providerId}
                roomId={selection.roomId}
                branchId={room.branchId}
                name={room.roomName}
              />
            )}
            {(canContinue || (shared && partnerCheckoutReady)) && (
              <p>
                {checkout ? (
                  <a
                    className="rs-button rs-button--primary"
                    href={checkout}
                    onClick={(event) => followPortalLink(event, checkout)}
                  >
                    {shared
                      ? 'Check price and availability'
                      : 'Continue to checkout'}
                  </a>
                ) : (
                  <a
                    href={search}
                    onClick={(event) => followPortalLink(event, search)}
                  >
                    {shared
                      ? 'Edit stay in Search'
                      : 'Complete stay details in Search'}
                  </a>
                )}
              </p>
            )}
          </div>
        </div>
      );
    }
  }
}

function StayEstimate({
  start,
  end,
  count,
  price,
}: {
  start: string;
  end: string;
  count: number;
  price: number;
}) {
  const nights = (Date.parse(end) - Date.parse(start)) / 86400000;
  return (
    <div className="stay-estimate">
      <span>
        {nights} {nights === 1 ? 'night' : 'nights'} × {count}{' '}
        {count === 1 ? 'room' : 'rooms'}
      </span>
      <strong>Est. {roomCurrency.format(nights * count * price)}</strong>
    </div>
  );
}

function RoomDetails({
  selection,
  partnerCheckoutReady,
}: {
  selection: RoomSelection;
  partnerCheckoutReady: boolean;
}) {
  const { providerId, criteria } = selection;
  const [state, setState] = useState<RoomDetailOutcome | { kind: 'loading' }>({
    kind: 'loading',
  });
  const [providerName, setProviderName] = useState<string>();
  const [attempt, setAttempt] = useState(0);
  const headingRef = useRef<HTMLHeadingElement>(null);
  useEffect(
    () => watchRoomSelection(selection, setState, setProviderName),
    [attempt, selection],
  );

  const list = providerRoomsHref(providerId, criteria) ?? '/search';
  return (
    <section className="room-page rs-stay">
      <a href={list} onClick={(event) => followPortalLink(event, list)}>
        Back to provider rooms
      </a>
      <header className="room-heading">
        <div>
          {providerName && <p className="room-provider">{providerName}</p>}
          <h1 ref={headingRef} tabIndex={-1}>
            {state.kind === 'detail' ? state.room.roomName : 'Room details'}
          </h1>
          <StaySummary
            stay={criteria}
            catalogueOnly={Boolean(sharedMarketOwner(criteria.cityCode))}
          />
        </div>
      </header>
      <RoomDetailFeedback
        state={state}
        selection={selection}
        partnerCheckoutReady={partnerCheckoutReady}
        retry={() => {
          headingRef.current?.focus();
          setState({ kind: 'loading' });
          setAttempt((current) => current + 1);
        }}
      />
      {state.kind === 'detail' && (
        <>
          <RoomLocation room={state.room} selection={selection} />
          {!sharedMarketOwner(criteria.cityCode) && (
            <MoreStays selection={selection} />
          )}
        </>
      )}
    </section>
  );
}

type RoomDetailsPageProps = PortalPageProps & {
  // The Checkout owner supplies this only for registered markets with a verified quote path.
  canStartPartnerCheckout?: (cityCode: string, owner: string) => boolean;
};

export function RoomDetailsPage({
  href,
  canStartPartnerCheckout,
}: RoomDetailsPageProps) {
  const selection = parseRoomDetailHref(href);
  const problem = selection && stayProblem(selection.criteria);
  if (selection && problem)
    return <UpdateRoomStay {...selection} problem={problem} />;
  if (
    selection?.criteria.checkInDate &&
    !sharedMarketOwner(selection.criteria.cityCode) &&
    selection.criteria.checkInDate < localToday(selection.criteria.cityCode)
  )
    return <UpdateRoomStay {...selection} />;
  if (selection) {
    const { cityCode } = selection.criteria;
    const owner = registeredSharedMarketOwner(cityCode);
    return (
      <RoomDetails
        key={href}
        selection={selection}
        partnerCheckoutReady={Boolean(
          owner && canStartPartnerCheckout?.(cityCode, owner),
        )}
      />
    );
  }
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
