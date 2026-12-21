import { useEffect, useState, type ReactNode, type Ref } from 'react';
import { useCountUp } from '../../shared/headless/useCountUp';
import { TravelIcon } from '../../shared/ui/TravelGraphics';
import {
  countryName,
  destinationLabel,
  marketFor,
} from '../discovery/destinations';
import { roomPhotos } from '../discovery/RoomGallery';
import {
  roomDetailHref,
  watchRoomSelection,
  type Room,
  type RoomDetailOutcome,
  type RoomSelection,
} from '../discovery/roomList';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import type { Quote } from './commerceService';

const date = new Intl.DateTimeFormat('en-GB', {
  day: 'numeric',
  month: 'short',
  year: 'numeric',
  timeZone: 'UTC',
});

export function CheckoutProgress() {
  return (
    <ol className="checkout-steps" aria-label="Booking progress">
      <li>
        <span aria-hidden="true">✓</span>Your selection
      </li>
      <li>
        <span aria-hidden="true">✓</span>Your details
      </li>
      <li aria-current="step">
        <span aria-hidden="true">3</span>Payment
      </li>
    </ol>
  );
}

export function StayOverview({
  selection,
  onRoomCheck,
}: {
  selection: RoomSelection;
  onRoomCheck: (outcome: RoomDetailOutcome['kind']) => void;
}) {
  const [room, setRoom] = useState<Room>();
  const [name, setName] = useState<string>();
  const [photoFailed, setPhotoFailed] = useState(false);
  useEffect(
    () =>
      watchRoomSelection(
        selection,
        (state) => {
          if (state.kind === 'detail') setRoom(state.room);
          onRoomCheck(state.kind);
        },
        setName,
      ),
    [selection, onRoomCheck],
  );
  const { criteria, roomId, providerId, branchId } = selection;
  const market = marketFor(criteria.cityCode);
  const city = market ? destinationLabel(market) : criteria.city;
  const photo = room && roomPhotos(room)[0];
  // Checkout only accepts a selection with both calendar dates. UTC keeps DST out of the count.
  const start = criteria.checkInDate!;
  const end = criteria.checkOutDate!;
  const nights = (Date.parse(end) - Date.parse(start)) / 86_400_000;
  return (
    <section className="checkout-stay" aria-label="Your selection">
      <div className="checkout-property">
        {photo && !photoFailed ? (
          <img src={photo} alt="" onError={() => setPhotoFailed(true)} />
        ) : (
          <span>
            <TravelIcon name="stay" />
          </span>
        )}
        <div>
          <h2>{name || city}</h2>
          <p>
            {name && `${city}, `}
            {countryName(criteria.country)}
          </p>
          <strong>{room?.roomName || 'Selected room'}</strong>
        </div>
      </div>
      <dl className="checkout-dates">
        <div>
          <dt>Check-in</dt>
          <dd>
            <time dateTime={start}>{date.format(Date.parse(start))}</time>
          </dd>
        </div>
        <div>
          <dt>Check-out</dt>
          <dd>
            <time dateTime={end}>{date.format(Date.parse(end))}</time>
          </dd>
        </div>
      </dl>
      <div className="checkout-length">
        <strong>
          {nights} {nights === 1 ? 'night' : 'nights'} · {criteria.roomQuantity}{' '}
          {criteria.roomQuantity === 1 ? 'room' : 'rooms'}
        </strong>
        <a href={roomDetailHref(providerId, roomId, criteria, branchId)}>
          Review room details
        </a>
      </div>
    </section>
  );
}

export function GuestDetails({ selection }: { selection: RoomSelection }) {
  const { adults, children } = selection.criteria;
  return (
    <section className="checkout-guests" aria-label="Your details">
      <div>
        <h2>Your details</h2>
        <p>You’re signed in. You can track this booking in Trips.</p>
      </div>
      <strong>
        {adults} {adults === 1 ? 'adult' : 'adults'}
        {children
          ? ` · ${children} ${children === 1 ? 'child' : 'children'}`
          : ''}
      </strong>
    </section>
  );
}

export function PriceSummary({
  quote,
  previous,
  heading,
  children,
}: {
  quote: Quote;
  previous?: Quote;
  heading: Ref<HTMLHeadingElement>;
  children: ReactNode;
}) {
  const { currency, amountMinor, discountAmountMinor } = quote;
  const beforeDiscount = amountMinor + discountAmountMinor;
  const displayedTotal = useCountUp(amountMinor);
  return (
    <section className="checkout-price" aria-label="Price summary">
      <h2 tabIndex={-1} ref={heading}>
        {previous ? 'Review the new total' : 'Price summary'}
      </h2>
      <dl className="purchase-prices">
        {previous && (
          <div>
            <dt>Previous total</dt>
            <dd>
              {formatBookingMoney(previous.currency, previous.amountMinor)}
            </dd>
          </div>
        )}
        {discountAmountMinor > 0 && (
          <>
            {Number.isSafeInteger(beforeDiscount) && (
              <div>
                <dt>Room price</dt>
                <dd>{formatBookingMoney(currency, beforeDiscount)}</dd>
              </div>
            )}
            <div className="checkout-saving">
              <dt>Discount</dt>
              <dd>−{formatBookingMoney(currency, discountAmountMinor)}</dd>
            </div>
          </>
        )}
        <div>
          <dt>Total</dt>
          <dd className="rs-digits">
            <span aria-hidden="true">
              {formatBookingMoney(currency, displayedTotal)}
            </span>
            <span className="rs-visually-hidden">
              {formatBookingMoney(currency, amountMinor)}
            </span>
          </dd>
        </div>
      </dl>
      {children}
    </section>
  );
}
