import { useCallback, useEffect, useRef, useState } from 'react';
import { navigate } from '../../app/navigation';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import {
  checkoutSelection,
  roomDetailHref,
  watchRoomSelection,
  type RoomSelection,
  type Room,
} from '../discovery/roomList';
import { StaySummary } from '../discovery/RoomStaySummary';
import { roomPhotos } from '../discovery/RoomGallery';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import type { Booking } from '../trips/model/booking.types';
import type { BookingService } from '../trips/services/bookingService';
import {
  api,
  CheckoutError,
  isId,
  quoteStay,
  stayRequest,
  type Result,
  type Quote,
} from './commerceService';
import { useOnline } from './session';

const money = (q: Quote) => formatBookingMoney(q.currency, q.amountMinor);
const orderLink = (id: string) => '/trips/' + id;

export function PaymentRecovery({
  bookingId,
  service,
}: {
  bookingId: string;
  service: BookingService;
}) {
  const { busy, error, run } = useAsyncAction();
  const [order, setOrder] = useState<Booking>();
  const online = useOnline();
  useEffect(() => {
    void run(async (signal) => {
      const current = await service.detail(bookingId, signal);
      if (!signal.aborted) setOrder(current);
    });
  }, [bookingId, service, run]);
  function confirm() {
    const id = order?.paymentId;
    if (!isId(id)) return;
    void run(async (signal) => {
      await api('demo/payments/' + id + '/confirm', signal, {
        purpose: 'BOOKING',
      });
      navigate(orderLink(bookingId), true);
    });
  }
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Check your <em>payment</em>
      </h1>
      {busy && <p role="status">Checking your original payment…</p>}
      {order && (
        <p>
          {order.roomName} ·{' '}
          {formatBookingMoney(order.currency, order.amountMinor)}
        </p>
      )}
      {order &&
        (order.status === 'RECONCILING_PAYMENT' &&
        order.paymentStatus === 'PROCESSING' &&
        isId(order.paymentId) ? (
          <div className="purchase-actions">
            <button
              type="button"
              className="rs-button rs-button--primary"
              disabled={!online || busy}
              onClick={confirm}
            >
              Confirm test payment
            </button>
          </div>
        ) : (
          <p>This order no longer needs payment confirmation.</p>
        ))}
      {error !== undefined && (
        <p role="alert">
          {error ||
            'We couldn’t check the original order. Return to Trips and try again.'}
        </p>
      )}
      <a href={orderLink(bookingId)}>Return to Trips</a>
    </section>
  );
}

function StayOverview({
  selection,
  setBranchVerified,
}: {
  selection: RoomSelection;
  setBranchVerified: (verified: boolean) => void;
}) {
  const [room, setRoom] = useState<Room>();
  const [name, setName] = useState<string>();
  useEffect(
    () =>
      watchRoomSelection(
        selection,
        (state) => {
          if (state.kind === 'detail') setRoom(state.room);
          if (selection.branchId) setBranchVerified(state.kind === 'detail');
        },
        setName,
      ),
    [selection, setBranchVerified],
  );
  const { criteria, roomId, providerId, branchId } = selection;
  const photo = room && roomPhotos(room)[0];
  return (
    <section className="stay-overview">
      {photo && <img src={photo} alt={room.roomName} />}
      <div>
        <h2>{name || criteria.city}</h2>
        <p>{room?.roomName || 'Selected room'}</p>
        <StaySummary stay={criteria} />
        <a href={roomDetailHref(providerId, roomId, criteria, branchId)}>
          Review room details
        </a>
      </div>
    </section>
  );
}

export function CheckoutPage({
  href,
  customer,
}: {
  href: string;
  customer: string;
}) {
  const [selection] = useState(() => checkoutSelection(href));
  const [branchVerified, setBranchVerified] = useState(false);
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Review your <em>stay</em>
      </h1>
      {selection ? (
        <div className="purchase-layout">
          <StayOverview
            selection={selection}
            setBranchVerified={setBranchVerified}
          />
          {!selection.branchId || branchVerified ? (
            <QuoteReview selection={selection} customer={customer} />
          ) : (
            <p role="status">
              Checkout is available after the selected branch is confirmed.
            </p>
          )}
        </div>
      ) : (
        <p role="alert">
          Choose valid dates and no more rooms than guests.{' '}
          <a href="/search">Find a room</a>
        </p>
      )}
    </section>
  );
}

function QuoteReview({
  selection,
  customer,
}: {
  selection: RoomSelection;
  customer: string;
}) {
  const storage =
    'roomscanner:stay:' +
    customer +
    ':' +
    JSON.stringify(stayRequest(selection));
  const { run, busy, error } = useAsyncAction();
  const online = useOnline();
  const [quote, setQuote] = useState<Quote>();
  const [previous, setPrevious] = useState<Quote>();
  const [accepted, setAccepted] = useState<string>();
  const [expired, setExpired] = useState(false);
  const [token, setToken] = useState('demo_success');
  const [pending, setPending] = useState(false);
  const [booking, setBooking] = useState<string>();
  const [message, setMessage] = useState('');
  const heading = useRef<HTMLHeadingElement>(null);
  const initialKey = useRef(crypto.randomUUID());

  useEffect(() => {
    if (!quote) return;
    function expire() {
      setExpired(true);
      setAccepted(undefined);
      setMessage('This quote expired.');
    }
    const delay = Date.parse(quote.expiresAt) - Date.now();
    const timer = setTimeout(expire, Math.max(0, delay));
    if (previous) heading.current?.focus();
    return () => clearTimeout(timer);
  }, [quote, previous]);

  async function recover(id: string, signal: AbortSignal) {
    setPending(true);
    const result = await api<Result>(
      'demo/recover?quoteId=' + encodeURIComponent(id),
      signal,
    );
    if (!isId(result.bookingId))
      throw new Error('We could not verify your original order yet.');
    setBooking(result.bookingId);
  }

  const load = useCallback(
    (quote?: Quote, reprice = false) => {
      void run(async (signal) => {
        setAccepted(undefined);
        setMessage('');
        const saved = sessionStorage.getItem(storage);
        if (saved) {
          try {
            await recover(saved, signal);
            return;
          } catch (cause) {
            if (!(
              cause instanceof CheckoutError &&
              [402, 404].includes(cause.status)
            ))
              throw cause;
            if (cause.status === 402) setMessage(cause.message);
          }
        }
        // An interrupted request can still claim the intent after a 404. Refresh
        // under the original handle so the server serializes the two operations.
        const replacement = await quoteStay(
          selection,
          quote || saved ? crypto.randomUUID() : initialKey.current,
          signal,
          saved ?? quote?.quoteId,
          reprice,
        );
        if (saved) {
          sessionStorage.removeItem(storage);
          setPending(false);
        }
        setPrevious(quote);
        setQuote(replacement);
        setExpired(false);
      });
    },
    [run, selection, storage],
  );
  useEffect(() => {
    load();
  }, [load]);

  function submit() {
    if (
      !quote ||
      accepted !== quote.quoteId ||
      Date.parse(quote.expiresAt) <= Date.now() ||
      pending ||
      !online
    )
      return;
    void run(async (signal) => {
      // Save only the opaque quote handle before sending. Never persist the payment method.
      sessionStorage.setItem(storage, quote.quoteId);
      setPending(true);
      setMessage('');
      try {
        const result = await api<Result>(
          'bookings',
          signal,
          {
            ...stayRequest(selection),
            acceptedQuoteId: quote.quoteId,
            paymentMethodToken: token,
          },
          crypto.randomUUID(),
        );
        if (!isId(result.bookingId) || !isId(result.paymentId))
          throw new Error(
            'Order confirmation is incomplete. Check the original payment.',
          );
        navigate(orderLink(result.bookingId));
      } catch (cause) {
        if (
          cause instanceof CheckoutError &&
          ([400, 402, 404, 422].includes(cause.status) ||
            ['PRICE_CHANGED', 'QUOTE_EXPIRED', 'OWNER_UNAVAILABLE'].includes(
              cause.code,
            ))
        ) {
          sessionStorage.removeItem(storage);
          setPending(false);
          setAccepted(undefined);
          setMessage(cause.message);
          if (cause.status !== 402) setExpired(true);
        } else throw cause;
      }
    });
  }

  return (
    <section className="purchase-summary" aria-busy={busy}>
      <h2 tabIndex={-1} ref={heading}>
        {booking
          ? 'Your order'
          : pending
            ? 'Checking your payment'
            : previous
              ? 'Review the new total'
              : 'Price summary'}
      </h2>
      {booking ? (
        <>
          <p>
            This stay has an existing order. Check its payment and booking
            status in Trips.
          </p>
          <a className="rs-button rs-button--primary" href={orderLink(booking)}>
            View order status
          </a>
        </>
      ) : pending ? (
        <>
          <p role="status">
            Payment may still be processing. Check this order before taking
            another action.
          </p>
          <button
            type="button"
            className="rs-button"
            disabled={busy || !online}
            onClick={() => load(quote)}
          >
            Recover original order
          </button>
        </>
      ) : quote ? (
        <>
          <dl className="purchase-prices">
            {previous && (
              <div>
                <dt>Previous total</dt>
                <dd>{money(previous)}</dd>
              </div>
            )}
            <div>
              <dt>Discount included</dt>
              <dd>
                {formatBookingMoney(quote.currency, quote.discountAmountMinor)}
              </dd>
            </div>
            <div>
              <dt>Total</dt>
              <dd>{money(quote)}</dd>
            </div>
          </dl>
          <p role="status">
            {expired ? (
              'Refresh to check availability and review the latest price.'
            ) : (
              <>
                Valid until{' '}
                <time dateTime={quote.expiresAt}>
                  {new Date(quote.expiresAt).toLocaleTimeString()}
                </time>
                . Your room is not reserved yet.
              </>
            )}
          </p>
          {!expired && (
            <>
              <label className="rs-choice">
                <input
                  type="checkbox"
                  checked={accepted === quote.quoteId}
                  disabled={busy}
                  onChange={(event) =>
                    setAccepted(
                      event.target.checked ? quote.quoteId : undefined,
                    )
                  }
                />
                {previous ? 'Accept new total' : 'I accept this total'} ·{' '}
                {money(quote)}
              </label>
              <label>
                Simulated payment
                <select
                  className="rs-field"
                  value={token}
                  onChange={(event) => setToken(event.target.value)}
                >
                  <option value="demo_success">Approved</option>
                  <option value="demo_decline">Declined</option>
                  <option value="demo_pending">Pending confirmation</option>
                  <option value="demo_lost">Lost response</option>
                </select>
              </label>
              <button
                className="rs-button rs-button--primary"
                aria-disabled={!accepted || busy || !online}
                type="button"
                onClick={submit}
              >
                Pay {money(quote)}
              </button>
            </>
          )}
          <div className="purchase-actions">
            <button
              className="rs-button"
              disabled={busy || !online}
              type="button"
              onClick={() => load(quote)}
            >
              Refresh quote
            </button>
            <button
              className="purchase-link"
              type="button"
              disabled={busy || !online}
              onClick={() => load(quote, true)}
            >
              Simulate price change
            </button>
          </div>
        </>
      ) : busy ? (
        <p role="status">Checking availability and price…</p>
      ) : (
        <button className="rs-button" type="button" onClick={() => load()}>
          Retry quote
        </button>
      )}
      {message && <p role="alert">{message}</p>}
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
