import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type FormEvent,
} from 'react';
import { navigate } from '../../app/navigation';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import { api, isId } from './commerceService';
import { useCommerce, useOnline } from './session';

const states = {
  QUOTED: 'Review your quote',
  SUPERSEDED: 'Quote replaced',
  OUTCOME_UNKNOWN: 'Waiting for a booking reference',
  PENDING_APPROVAL: 'Awaiting provider approval',
  CONFIRMED: 'Confirmed',
  CANCELLED: 'Cancelled',
};
const payments = {
  UNPAID: 'Unpaid',
  PAID: 'Paid to room owner',
  REFUND_PENDING: 'Owner refund pending',
  REFUNDED: 'Refunded by owner',
  REFUND_FAILED: 'Owner refund failed. Contact the property.',
};
type Order = {
  orderId: string;
  quoteId: string;
  paymentSessionId: string;
  pmsBookingId: string;
  bookingId: string | null;
  amountMinor: number;
  currency: string;
  checkInDate: string;
  checkOutDate: string;
  adults: number;
  children: number;
  roomQuantity: number;
  cancellationPolicy: string;
  expiresAt: string;
  paymentStatus: keyof typeof payments;
  status: keyof typeof states;
  fundsVersion: number;
};

function validFunds(order: Order) {
  switch (order.status) {
    case 'QUOTED':
    case 'SUPERSEDED':
      return order.paymentStatus === 'UNPAID';
    case 'CANCELLED':
      return ['REFUND_PENDING', 'REFUNDED', 'REFUND_FAILED'].includes(
        order.paymentStatus,
      );
    default:
      return order.paymentStatus === 'PAID';
  }
}

function verified(order: Order, id: string) {
  if (
    !order ||
    !isId(id) ||
    order.orderId !== id ||
    !isId(order.quoteId) ||
    !isId(order.paymentSessionId) ||
    !Object.hasOwn(states, order.status) ||
    !Object.hasOwn(payments, order.paymentStatus) ||
    !validFunds(order) ||
    !Number.isSafeInteger(order.amountMinor) ||
    order.amountMinor <= 0 ||
    order.currency !== 'USD' ||
    !Number.isFinite(Date.parse(order.expiresAt)) ||
    typeof order.cancellationPolicy !== 'string' ||
    !order.cancellationPolicy.trim() ||
    !Number.isFinite(Date.parse(order.checkInDate)) ||
    !Number.isFinite(Date.parse(order.checkOutDate)) ||
    order.checkInDate >= order.checkOutDate ||
    !Number.isSafeInteger(order.adults) ||
    order.adults < 1 ||
    !Number.isSafeInteger(order.children) ||
    order.children < 0 ||
    !Number.isSafeInteger(order.roomQuantity) ||
    order.roomQuantity < 1 ||
    typeof order.pmsBookingId !== 'string' ||
    !order.pmsBookingId.trim() ||
    !Number.isSafeInteger(order.fundsVersion) ||
    order.fundsVersion < 0
  )
    throw new Error('The partner response could not be verified. Check Trips.');
  return order;
}
const link = (id: string) => '/trips?partner=' + id;
const total = (order: Order) =>
  formatBookingMoney(order.currency, order.amountMinor);
const path = 'demo/partner';
const partyLabels = { adults: 'Adults', children: 'Children', rooms: 'Rooms' };
const room = {
  providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
  roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
  cityCode: 'VN-HAN',
};

function day(offset: number) {
  return new Date(Date.now() + offset * 86400000 + 7 * 3600000)
    .toISOString()
    .slice(0, 10);
}

export function PartnerStay() {
  const online = useOnline();
  const customer = useCommerce()!.login.customerId;
  const { run, busy, error } = useAsyncAction();
  const [checkIn, setCheckIn] = useState(day(7));
  const [checkOut, setCheckOut] = useState(day(8));
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const stay = {
      ...room,
      checkInDate: checkIn,
      checkOutDate: checkOut,
      adults: Number(data.get('adults')),
      children: Number(data.get('children')),
      roomQuantity: Number(data.get('rooms')),
    };
    void run(async (signal) => {
      if (checkOut <= checkIn)
        throw new Error('Choose a check-out date after check-in.');
      const guests = stay.adults + stay.children;
      if (guests < stay.roomQuantity || guests > 2 * stay.roomQuantity)
        throw new Error('Choose one or two guests per room.');
      const storage =
        'roomscanner:partner-quote:' + customer + ':' + JSON.stringify(stay);
      let key: string;
      try {
        const saved = sessionStorage.getItem(storage);
        key = saved && isId(saved) ? saved : crypto.randomUUID();
        sessionStorage.setItem(storage, key);
      } catch {
        throw new Error(
          'Allow tab storage to recover your quote, or check Partner stays in Trips.',
        );
      }
      const quote = await api<Order>(path, signal, { stay }, key);
      const order = verified(quote, quote.orderId);
      try {
        sessionStorage.removeItem(storage);
      } catch {
        // The verified order is still accessible in Trips.
      }
      navigate(link(order.orderId));
    });
  }
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Stay in <em>Hanoi</em>
      </h1>
      <div className="purchase-layout">
        <div className="stay-overview">
          <img
            src="/src/features/discovery/fixtures/double.webp"
            alt="Sample double room"
          />
          <div>
            <h2>Hanoi Lotus Hotel</h2>
            <p>Lotus Double · Free Wi-Fi · 2 guests per room</p>
            <p>
              From USD 50 per night. The owner checks dates and sets the final
              price.
            </p>
            <a href={link('all')}>View partner stays in Trips</a>
          </div>
        </div>
        <form className="purchase-summary" onSubmit={submit}>
          <h2>Check your dates</h2>
          <label>
            Check-in
            <input
              className="rs-field"
              type="date"
              required
              min={day(0)}
              value={checkIn}
              onChange={(e) => setCheckIn(e.target.value)}
            />
          </label>
          <label>
            Check-out
            <input
              className="rs-field"
              type="date"
              required
              min={checkIn}
              value={checkOut}
              onChange={(e) => setCheckOut(e.target.value)}
            />
          </label>
          <div className="partner-party">
            {(['adults', 'children', 'rooms'] as const).map((name) => (
              <label key={name}>
                {partyLabels[name]}
                <input
                  className="rs-field"
                  type="number"
                  name={name}
                  min={name === 'children' ? 0 : 1}
                  max={name === 'rooms' ? 4 : 8}
                  required
                  defaultValue={
                    name === 'children' ? 0 : name === 'rooms' ? 1 : 2
                  }
                />
              </label>
            ))}
          </div>
          <button
            type="submit"
            disabled={busy || !online}
            className="rs-button rs-button--primary"
          >
            {busy ? 'Checking price…' : 'Get owner quote'}
          </button>
          {error && <p role="alert">{error}</p>}
        </form>
      </div>
    </section>
  );
}

export function PartnerHistory() {
  const { run, busy, error } = useAsyncAction();
  const [orders, setOrders] = useState<Order[]>();
  const online = useOnline();
  const load = useCallback(() => {
    void run(async (signal) => {
      const data = await api<Order[]>(path, signal);
      if (!Array.isArray(data))
        throw new Error(
          'Couldn’t load your partner stays. Refresh to try again.',
        );
      setOrders(data.map((order) => verified(order, order?.orderId)));
    });
  }, [run]);
  useEffect(() => {
    if (online) load();
  }, [load, online]);
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Partner <em>stays</em>
      </h1>
      <div className="purchase-actions">
        <a href="/trips">My Trips</a>
        <a href="/checkout?partner=hanoi">New Hanoi stay</a>
        <button className="rs-button" disabled={busy || !online} onClick={load}>
          Refresh stays
        </button>
      </div>
      {!online && (
        <p role="status">
          You’re offline. Partner stays will refresh when you reconnect.
        </p>
      )}
      {busy && online && <p role="status">Loading stays…</p>}
      {error && <p role="alert">{error}</p>}
      {orders?.length === 0 && !error && !busy && online && (
        <p role="status">
          No partner stays yet.{' '}
          <a href="/checkout?partner=hanoi">Get an owner quote in Hanoi</a>
        </p>
      )}
      {orders?.map((order) => (
        <a
          className="partner-row"
          key={order.orderId}
          href={link(order.orderId)}
        >
          <strong>Hanoi Lotus Hotel · {total(order)}</strong>
          <span>
            {order.checkInDate} to {order.checkOutDate}
          </span>
          <span>
            {states[order.status]} · {payments[order.paymentStatus]}
          </span>
        </a>
      ))}
    </section>
  );
}

export function PartnerOrder({ id }: { id: string }) {
  const { run, busy, error } = useAsyncAction();
  const online = useOnline();
  const [order, setOrder] = useState<Order>();
  const [accepted, setAccepted] = useState(false);
  const [needsAcceptance, setNeedsAcceptance] = useState(false);
  const acceptBox = useRef<HTMLInputElement>(null);
  const [expired, setExpired] = useState(false);
  const [lost, setLost] = useState(false);
  const [cancel, setCancel] = useState(false);
  const url = path + '/' + id;
  const load = useCallback(() => {
    void run(async (signal) => {
      setAccepted(false);
      setOrder(verified(await api<Order>(url, signal), id));
    });
  }, [run, url, id]);
  useEffect(load, [load]);
  useEffect(() => {
    if (!order || order.status !== 'QUOTED') return;
    const timer = setTimeout(
      () => setExpired(true),
      Math.max(0, Date.parse(order.expiresAt) - Date.now()),
    );
    return () => clearTimeout(timer);
  }, [order]);
  function act(action: string) {
    if (!online || !order) return;
    const {
      quoteId,
      paymentSessionId,
      fundsVersion,
      checkInDate,
      checkOutDate,
      adults,
      children,
      roomQuantity,
    } = order;
    void run(async (signal) => {
      setCancel(false);
      setAccepted(false);
      if (action === 'REFRESH') {
        const stay = {
          ...room,
          checkInDate,
          checkOutDate,
          adults,
          children,
          roomQuantity,
        };
        const next = await api<Order>(
          path,
          signal,
          { stay, replacesOrderId: id },
          'replace-' + id,
        );
        navigate(link(verified(next, next.orderId).orderId), true);
        return;
      }
      const result = await api<Order>(
        url,
        signal,
        { action, quoteId, paymentSessionId, version: fundsVersion },
        [id, action, fundsVersion].join('-'),
      );
      if (
        result.quoteId !== quoteId ||
        result.paymentSessionId !== paymentSessionId ||
        result.fundsVersion < fundsVersion ||
        result.amountMinor !== order.amountMinor
      ) {
        throw new Error(
          'The owner response did not match this order. Refresh status before continuing.',
        );
      }
      setOrder(verified(result, id));
    });
  }
  const disabled = busy || !online;
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Hanoi <em>Lotus Hotel</em>
      </h1>
      <div className="purchase-actions">
        <a href={link('all')}>All partner stays</a>
        <button className="rs-button" disabled={disabled} onClick={load}>
          Refresh status
        </button>
      </div>
      {busy && <p role="status">Checking with the owner…</p>}
      {error && <p role="alert">{error}</p>}
      {order && (
        <div className="purchase-layout">
          <div className="stay-overview">
            <img
              src="/src/features/discovery/fixtures/double.webp"
              alt="Sample double room"
            />
            <div>
              <h2>Lotus Double</h2>
              <p>
                {order.checkInDate} to {order.checkOutDate} ·{' '}
                {order.adults + order.children}{' '}
                {order.adults + order.children === 1 ? 'guest' : 'guests'} ·{' '}
                {order.roomQuantity}{' '}
                {order.roomQuantity === 1 ? 'room' : 'rooms'}
              </p>
              <details>
                <summary>Booking references</summary>
                <p>Order · {id}</p>
                <p>Partner reference · {order.pmsBookingId}</p>
                {order.bookingId && <p>Owner booking · {order.bookingId}</p>}
              </details>
            </div>
          </div>
          <div className="purchase-summary">
            <h2 role="status">{states[order.status]}</h2>
            <p>{payments[order.paymentStatus]}</p>
            <p>{order.cancellationPolicy}</p>
            <dl className="purchase-prices">
              <div>
                <dt>Owner total</dt>
                <dd>{total(order)}</dd>
              </div>
            </dl>
            {order.status === 'QUOTED' && (
              <>
                <p>
                  {expired
                    ? 'Quote expired.'
                    : 'Valid until ' +
                      new Date(order.expiresAt).toLocaleString()}
                </p>
                {!expired && (
                  <>
                    <label className="rs-choice">
                      <input
                        ref={acceptBox}
                        type="checkbox"
                        checked={accepted}
                        onChange={(e) => {
                          setNeedsAcceptance(false);
                          setAccepted(e.target.checked);
                        }}
                      />
                      I accept the owner’s total and cancellation policy
                    </label>
                    <label className="rs-choice">
                      <input
                        type="checkbox"
                        checked={lost}
                        onChange={(e) => setLost(e.target.checked)}
                      />
                      Simulate a lost booking reply
                    </label>
                    <button
                      className="rs-button rs-button--primary"
                      disabled={disabled}
                      aria-disabled={!accepted}
                      aria-describedby={
                        needsAcceptance ? 'partner-acceptance' : undefined
                      }
                      onClick={() => {
                        if (!accepted) {
                          setNeedsAcceptance(true);
                          acceptBox.current?.focus();
                          return;
                        }
                        act(lost ? 'LOST_REPLY' : 'OWNER_PAID');
                      }}
                    >
                      Simulate payment to owner
                    </button>
                    {needsAcceptance && (
                      <p id="partner-acceptance" role="alert">
                        Tick the box to accept the owner’s total, then pay.
                      </p>
                    )}
                  </>
                )}
                <button
                  className="rs-button"
                  disabled={disabled}
                  onClick={() => act('REFRESH')}
                >
                  Replace quote
                </button>
              </>
            )}
            {order.status === 'SUPERSEDED' && (
              <p>Use the newer order in Partner stays.</p>
            )}
            {order.status === 'OUTCOME_UNKNOWN' && (
              <>
                <p>
                  Payment received. A reservation is still unverified. Do not
                  pay again.
                </p>
                <button
                  className="rs-button"
                  disabled={disabled}
                  onClick={() => act('CREATE_RESOLVED')}
                >
                  Simulate booking reply
                </button>
              </>
            )}
            {order.status === 'PENDING_APPROVAL' && (
              <button
                className="rs-button rs-button--primary"
                disabled={disabled}
                onClick={() => act('BOOKING_CONFIRMED')}
              >
                Simulate owner confirmation
              </button>
            )}
            {['PENDING_APPROVAL', 'CONFIRMED', 'OUTCOME_UNKNOWN'].includes(
              order.status,
            ) &&
              (cancel ? (
                <div className="purchase-actions">
                  <button
                    className="rs-button"
                    onClick={() => setCancel(false)}
                  >
                    Keep stay
                  </button>
                  <button
                    className="rs-button rs-button--danger"
                    disabled={disabled}
                    onClick={() => act('CANCEL')}
                  >
                    Confirm cancellation
                  </button>
                </div>
              ) : (
                <button
                  className="rs-button"
                  disabled={disabled}
                  onClick={() => setCancel(true)}
                >
                  Cancel stay
                </button>
              ))}
            {order.paymentStatus === 'REFUND_PENDING' && (
              <div className="purchase-actions">
                <button
                  className="rs-button"
                  disabled={disabled}
                  onClick={() => act('REFUNDED')}
                >
                  Simulate owner refund
                </button>
                <button
                  className="rs-button"
                  disabled={disabled}
                  onClick={() => act('REFUND_FAILED')}
                >
                  Simulate refund failure
                </button>
              </div>
            )}
          </div>
        </div>
      )}
    </section>
  );
}
