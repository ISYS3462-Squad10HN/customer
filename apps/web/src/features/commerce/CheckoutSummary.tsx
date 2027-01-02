import { useEffect, useState, type ReactNode, type Ref } from 'react';
import { TravelIcon } from '../../shared/ui/TravelGraphics';
import {
  countryName,
  destinationLabel,
  marketFor,
} from '../discovery/destinations';
import { DateRange } from '../discovery/DateRange';
import { GuestEditor, type StayEdits } from './CheckoutGuestEditor';
import { roomCover } from '../discovery/RoomGallery';
import { type Room, type RoomSelection } from '../discovery/roomList';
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
              disabled={(locked && step !== 2) || step > reached}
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

type RoomPreview = {
  selection: RoomSelection;
  room?: Room;
  providerName?: string;
};

function Property({ selection, room, providerName }: RoomPreview) {
  const { criteria } = selection;
  const market = marketFor(criteria.cityCode);
  const city = market ? destinationLabel(market) : criteria.city;
  const photo = room && roomCover(room, criteria.cityCode);
  const [failed, setFailed] = useState(false);
  return (
    <div className="checkout-property">
      {photo && !failed ? (
        <img
          src={photo}
          alt=""
          referrerPolicy="no-referrer"
          onError={() => setFailed(true)}
        />
      ) : (
        <span>
          <TravelIcon name="stay" />
        </span>
      )}
      <div>
        <h3>{providerName || city}</h3>
        <p>
          {providerName && city + ', '}
          {countryName(criteria.country)}
        </p>
        <strong>{room?.roomName || 'Selected room'}</strong>
      </div>
    </div>
  );
}

function StayDatesSummary({ selection }: { selection: RoomSelection }) {
  const { checkInDate: start, checkOutDate: end } = selection.criteria;
  return (
    <dl className="checkout-dates">
      {(
        [
          ['Check-in', start!],
          ['Check-out', end!],
        ] as const
      ).map(([label, value]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>
            <time dateTime={value}>{date.format(Date.parse(value))}</time>
          </dd>
        </div>
      ))}
    </dl>
  );
}

function stayLength({ criteria }: RoomSelection) {
  const nights =
    (Date.parse(criteria.checkOutDate!) - Date.parse(criteria.checkInDate!)) /
    86_400_000;
  return `${nights} ${nights === 1 ? 'night' : 'nights'} · ${criteria.roomQuantity} ${criteria.roomQuantity === 1 ? 'room' : 'rooms'}`;
}

export function StayOverview({
  onEdit,
  ...preview
}: RoomPreview & { onEdit?: (edits: StayEdits) => void }) {
  const { selection } = preview;
  return (
    <section className="checkout-stay" aria-label="Your selection">
      <h2 className="checkout-section-title" tabIndex={-1}>
        Review your stay
      </h2>
      <Property {...preview} />
      <StayDatesSummary selection={selection} />
      <div className="checkout-length">
        <strong>{stayLength(selection)}</strong>
        {onEdit && (
          <DateRange
            stay={selection.criteria}
            name={preview.room?.roomName || 'your selected room'}
            action="Save dates"
            onApply={({ arrival, departure }) =>
              onEdit({ checkInDate: arrival, checkOutDate: departure })
            }
          />
        )}
      </div>
    </section>
  );
}

/** Keep the room visible while the customer reviews their party or pays. */
export function StayReceipt(preview: RoomPreview) {
  const { selection } = preview;
  const guests = selection.criteria.adults! + selection.criteria.children!;
  return (
    <aside className="checkout-receipt" aria-label="Selected stay summary">
      <p className="checkout-eyebrow">Your stay</p>
      <Property {...preview} />
      <StayDatesSummary selection={selection} />
      <p className="checkout-receipt-party">
        {stayLength(selection)} · {guests} {guests === 1 ? 'guest' : 'guests'}
      </p>
    </aside>
  );
}

export function GuestDetails({
  selection,
  roomName,
  onEdit,
}: {
  selection: RoomSelection;
  roomName?: string;
  onEdit?: (edits: StayEdits) => void;
}) {
  const { adults, children, roomQuantity } = selection.criteria;
  return (
    <section className="checkout-guests" aria-label="Guest details">
      <h2 className="checkout-section-title" tabIndex={-1}>
        Confirm your guests
      </h2>
      <dl className="checkout-guest-list">
        {(
          [
            ['Adults', adults],
            ['Children', children],
            ['Rooms', roomQuantity],
          ] as const
        ).map(([label, count]) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd>{count}</dd>
          </div>
        ))}
      </dl>
      {onEdit && (
        <GuestEditor
          selection={selection}
          roomName={roomName}
          onSave={onEdit}
        />
      )}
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
