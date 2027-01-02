import { useEffect, useState, type ReactNode, type Ref } from 'react';
import { TravelIcon } from '../../shared/ui/TravelGraphics';
import {
  countryName,
  destinationLabel,
  marketFor,
} from '../discovery/destinations';
import { roomCover } from '../discovery/RoomGallery';
import {
  roomDetailHref,
  watchRoomSelection,
  type Room,
  type RoomDetailOutcome,
  type RoomSelection,
} from '../discovery/roomList';
import { searchHref } from '../discovery/searchCriteria';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import type { Quote } from './commerceService';

const date = new Intl.DateTimeFormat('en-GB', {
  day: 'numeric',
  month: 'short',
  year: 'numeric',
  timeZone: 'UTC',
});

export type CheckoutStep = 0 | 1 | 2;

export function QuoteCountdown({ expiresAt }: { expiresAt: string }) {
  const deadline = Date.parse(expiresAt);
  const [now, setNow] = useState(Date.now);
  const seconds = Math.max(0, Math.ceil((deadline - now) / 1000));

  useEffect(() => {
    const timer = window.setInterval(() => {
      const current = Date.now();
      setNow(current);
      if (current >= deadline) window.clearInterval(timer);
    }, 250);
    return () => window.clearInterval(timer);
  }, [deadline]);

  const minutes = Math.floor(seconds / 60);
  const remainder = seconds % 60;
  return (
    <p className="checkout-countdown">
      <span>Price expires in</span>{' '}
      <span role="timer" aria-label="Time left on this quote">
        <span aria-hidden="true">
          {minutes}:{String(remainder).padStart(2, '0')}
        </span>
        <span className="rs-visually-hidden">
          {minutes} minutes and {remainder} seconds
        </span>
      </span>
      <span className="checkout-countdown__note">
        Your room is not reserved yet.
      </span>
    </p>
  );
}

const checkoutSteps = [
  { step: 0, label: 'Stay', id: 'checkout-stay' },
  { step: 1, label: 'Guests', id: 'checkout-guests' },
  { step: 2, label: 'Payment', id: 'checkout-payment' },
] as const;

export function CheckoutProgress({
  current,
  reached,
  locked,
  onStep,
}: {
  current: CheckoutStep;
  reached: CheckoutStep;
  locked: boolean;
  onStep: (step: CheckoutStep) => void;
}) {
  return (
    <nav aria-label="Checkout progress">
      <ol className="checkout-steps">
        {checkoutSteps.map(({ step, label, id }) => (
          <li key={id}>
            <button
              type="button"
              aria-current={current === step ? 'step' : undefined}
              aria-controls={id}
              disabled={locked || step > reached}
              onClick={() => onStep(step)}
            >
              <span aria-hidden="true">{step + 1}</span>
              {label}
            </button>
          </li>
        ))}
      </ol>
    </nav>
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
  const photo = room && roomCover(room, criteria.cityCode);
  // Checkout only accepts a selection with both calendar dates. UTC keeps DST out of the count.
  const start = criteria.checkInDate!;
  const end = criteria.checkOutDate!;
  const nights = (Date.parse(end) - Date.parse(start)) / 86_400_000;
  return (
    <section className="checkout-stay" aria-label="Your selection">
      <h2 className="checkout-section-title" tabIndex={-1}>
        Review your stay
      </h2>
      <div className="checkout-property">
        {photo && !photoFailed ? (
          <img
            src={photo}
            alt=""
            referrerPolicy="no-referrer"
            onError={() => setPhotoFailed(true)}
          />
        ) : (
          <span>
            <TravelIcon name="stay" />
          </span>
        )}
        <div>
          <h3>{name || city}</h3>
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
        <a
          className="rs-button checkout-secondary"
          href={roomDetailHref(providerId, roomId, criteria, branchId)}
        >
          Edit stay
        </a>
      </div>
    </section>
  );
}

export function GuestDetails({ selection }: { selection: RoomSelection }) {
  const { criteria } = selection;
  const { adults, children, roomQuantity } = criteria;
  return (
    <section className="checkout-guests" aria-label="Guest details">
      <h2 className="checkout-section-title" tabIndex={-1}>
        Confirm your guests
      </h2>
      <dl className="checkout-guest-list">
        <div>
          <dt>Adults</dt>
          <dd>{adults}</dd>
        </div>
        <div>
          <dt>Children</dt>
          <dd>{children}</dd>
        </div>
        <div>
          <dt>Rooms</dt>
          <dd>{roomQuantity}</dd>
        </div>
      </dl>
      <p>Check that these counts match everyone travelling.</p>
      <a className="rs-button checkout-secondary" href={searchHref(criteria)}>
        Edit guests and rooms
      </a>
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
  previous?: Pick<Quote, 'currency' | 'amountMinor'>;
  heading: Ref<HTMLHeadingElement>;
  children: ReactNode;
}) {
  const { currency, amountMinor, discountAmountMinor } = quote;
  const beforeDiscount = amountMinor + discountAmountMinor;
  const change =
    previous &&
    (previous.amountMinor !== amountMinor || previous.currency !== currency)
      ? previous
      : undefined;
  return (
    <section className="checkout-price" aria-label="Price summary">
      <h2 tabIndex={-1} ref={heading}>
        {change ? 'Review the new total' : 'Price summary'}
      </h2>
      <dl className="purchase-prices">
        {change && (
          <div>
            <dt>Previous total</dt>
            <dd>{formatBookingMoney(change.currency, change.amountMinor)}</dd>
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
            {formatBookingMoney(currency, amountMinor)}
          </dd>
        </div>
      </dl>
      {children}
    </section>
  );
}
