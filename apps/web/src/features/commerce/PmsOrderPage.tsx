import { useEffect, useRef, useState } from 'react';
import { followPortalLink } from '../../app/navigation';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import { api, CheckoutError } from './commerceService';
import { leavePortal } from './leavePortal';
import {
  canAskNewPrice,
  canCancel,
  cancellationText,
  explanation,
  partnerLink,
  partnerPath,
  paymentText,
  quoteLink,
  readPaymentUrl,
  returnWarning,
  title,
  type PmsOrder,
} from './pmsStay';
import { usePmsOrder } from './usePmsOrder';

const payByFormat = new Intl.DateTimeFormat(undefined, {
  dateStyle: 'medium',
  timeStyle: 'short',
});

export function PmsOrderPage({
  id,
  hasReturned,
}: {
  id: string;
  hasReturned: boolean;
}) {
  const stay = usePmsOrder(id, hasReturned);
  const { order, busy, error, online, isStale } = stay;
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Hanoi <em>Lotus Hotel</em>
      </h1>
      <div className="purchase-actions">
        <a className="partner-link" href={partnerLink('all')}>
          All partner stays
        </a>
      </div>
      {!online && (
        <p role="status">
          You’re offline. This stay updates when you reconnect.
          {!order && stay.isReturning.current && returnWarning}
        </p>
      )}
      {!order && busy && <p role="status">Loading your stay…</p>}
      {!order && error && (
        <div className="partner-notice">
          <p role="alert">
            {error}
            {stay.isReturning.current && returnWarning}
          </p>
          <button
            type="button"
            className="rs-button"
            aria-disabled={busy || !online}
            onClick={() => online && void stay.load()}
          >
            Try again
          </button>
        </div>
      )}
      {order && (
        <div className="purchase-layout">
          <OrderStatus {...stay} order={order} />
          <StayDetails order={order} />
        </div>
      )}
      {order && isStale && online && (
        <p role="status">
          Couldn’t check for updates. This is the last status we received. We’ll
          keep trying.
        </p>
      )}
    </section>
  );
}

function StayDetails({ order }: { order: PmsOrder }) {
  const { checkInDate, checkOutDate, adults, children, roomQuantity } =
    order.stay;
  const guests = adults + children;
  return (
    <div className="stay-overview">
      <img
        src="/src/features/discovery/fixtures/double.webp"
        alt="Sample double room"
      />
      <div>
        <h2>Lotus Double</h2>
        <p>
          {checkInDate} to {checkOutDate} · {guests}{' '}
          {guests === 1 ? 'guest' : 'guests'} · {roomQuantity}{' '}
          {roomQuantity === 1 ? 'room' : 'rooms'}
        </p>
        <details>
          <summary>Booking references</summary>
          <p>Order · {order.orderId}</p>
          {order.pmsBookingId && <p>Partner · {order.pmsBookingId}</p>}
          {order.bookingId && <p>Hotel · {order.bookingId}</p>}
        </details>
      </div>
    </div>
  );
}

type StatusProps = Pick<
  ReturnType<typeof usePmsOrder>,
  'busy' | 'error' | 'online' | 'run' | 'send'
> & { order: PmsOrder };

function OrderStatus(props: StatusProps) {
  const { order, busy, error, online, send } = props;
  const isExpired = useHasExpired(order);
  const heading = useRef<HTMLHeadingElement>(null);
  const hasActed = useRef(false);
  const focused = useRef<Element>(null);
  // An action or an update can remove the focused button. Without this, keyboard users start over.
  useEffect(() => {
    const lostFocus = focused.current?.isConnected === false;
    if (busy || !(hasActed.current || lostFocus)) return;
    hasActed.current = false;
    if (document.activeElement === document.body) heading.current?.focus();
  }, [busy, order]);

  const isBlocked = busy || !online;
  const act = (action: () => unknown) => {
    if (isBlocked) return;
    hasActed.current = true;
    void action();
  };
  const payment = paymentText(order);
  const cancellation = cancellationText(order);
  return (
    <div
      className="purchase-summary"
      onFocus={({ target }) => (focused.current = target)}
      // Removing a focused control also blurs it. Only one that is still there was left on purpose.
      onBlur={({ target }) =>
        queueMicrotask(() => {
          if (target.isConnected && focused.current === target)
            focused.current = null;
        })
      }
    >
      <div className="partner-status" role="status">
        <h2 ref={heading} tabIndex={-1}>
          {title(order, isExpired)}
        </h2>
        <p>{explanation(order, isExpired)}</p>
        {payment && <p>{payment}</p>}
        {cancellation && <p>{cancellation}</p>}
      </div>
      <Price order={order} isExpired={isExpired} />
      {error && <p role="alert">{error}</p>}
      {order.status === 'QUOTE_UNANSWERED' && (
        <button
          type="button"
          className="rs-button rs-button--primary"
          aria-disabled={isBlocked}
          onClick={() => act(() => send('quote'))}
        >
          Ask again
        </button>
      )}
      {order.status === 'QUOTED' && !isExpired && (
        <PayOwner {...props} act={act} />
      )}
      {order.status === 'QUOTED' && order.paymentOpened && (
        <div className="partner-notice">
          <button
            type="button"
            className="rs-button"
            aria-disabled={isBlocked}
            aria-describedby="partner-paid-hint"
            onClick={() => act(() => send('payment-return'))}
          >
            I’ve paid
          </button>
          <p id="partner-paid-hint">
            Choose this only after paying. If the hotel finds no payment, you’ll
            need a new price.
          </p>
        </div>
      )}
      {canAskNewPrice(order) && (
        <a
          className="partner-link"
          href={quoteLink(order.orderId)}
          onClick={(event) => followPortalLink(event, quoteLink(order.orderId))}
        >
          Get a new price
        </a>
      )}
      {canCancel(order) && (
        <CancelStay
          isBlocked={isBlocked}
          isPayable={
            order.paymentOpened && ['QUOTED', 'EXPIRED'].includes(order.status)
          }
          onConfirm={(reason) =>
            act(async () => {
              await send('cancellation', reason ? { reason } : {});
            })
          }
        />
      )}
    </div>
  );
}

function Price({ order, isExpired }: { order: PmsOrder; isExpired: boolean }) {
  if (order.amountMinor === null || !order.currency) return null;
  const total = formatBookingMoney(order.currency, order.amountMinor);
  return (
    <>
      <dl className="purchase-prices">
        <div>
          <dt>Hotel’s total</dt>
          <dd>{total}</dd>
        </div>
      </dl>
      <p>{order.cancellationPolicy}</p>
      {order.status === 'QUOTED' && !isExpired && order.expiresAt && (
        <p>Pay before {payByFormat.format(new Date(order.expiresAt))}.</p>
      )}
    </>
  );
}

function PayOwner({
  order,
  busy,
  online,
  run,
  act,
}: StatusProps & { act: (action: () => unknown) => void }) {
  // Opening the payment page before was already an acceptance of this same price.
  const [isTicked, setIsTicked] = useState(false);
  const isAccepted = order.paymentOpened || isTicked;
  const [isReminded, setIsReminded] = useState(false);
  const box = useRef<HTMLInputElement>(null);
  // Commerce asks for this while another payment page may still take a payment. The answer is kept
  // only here, so it is asked again after a reload.
  const [separateStay, setSeparateStay] = useState<'asked' | 'wanted'>();
  const separateBox = useRef<HTMLInputElement>(null);
  useEffect(() => {
    if (separateStay === 'asked') separateBox.current?.focus();
  }, [separateStay]);
  const isReady = isAccepted && separateStay !== 'asked';
  function pay() {
    if (!isReady) {
      setIsReminded(true);
      (isAccepted ? separateBox : box).current?.focus();
      return;
    }
    const { squadCode, amountMinor, currency } = order;
    const consent = separateStay ? { squadCode, amountMinor, currency } : {};
    act(() =>
      run(async (signal) => {
        try {
          const { paymentUrl } = await api<{ paymentUrl?: unknown }>(
            `${partnerPath}/${order.orderId}/payment`,
            signal,
            consent,
          );
          leavePortal(readPaymentUrl(paymentUrl));
        } catch (cause) {
          if (
            !(cause instanceof CheckoutError) ||
            cause.code !== 'SEPARATE_STAY_UNCONFIRMED'
          )
            throw cause;
          setSeparateStay('asked');
        }
      }),
    );
  }
  return (
    <>
      {!order.paymentOpened && (
        <label className="rs-choice">
          <input
            ref={box}
            type="checkbox"
            checked={isTicked}
            onChange={(event) => {
              setIsReminded(false);
              setIsTicked(event.target.checked);
            }}
          />
          I accept the hotel’s total and cancellation policy
        </label>
      )}
      {separateStay && (
        <div className="partner-notice">
          <p id="partner-separate-hint">
            Another hotel payment of yours isn’t settled yet. It may still go
            through or be waiting for a refund, so paying here could mean paying
            twice. <a href={partnerLink('all')}>Check Partner stays</a>
          </p>
          <label className="rs-choice">
            <input
              ref={separateBox}
              type="checkbox"
              name="separateStay"
              aria-describedby="partner-separate-hint"
              checked={separateStay === 'wanted'}
              onChange={(event) => {
                setIsReminded(false);
                setSeparateStay(event.target.checked ? 'wanted' : 'asked');
              }}
            />
            I want this as a separate stay and will pay Hanoi Lotus Hotel{' '}
            {formatBookingMoney(order.currency!, order.amountMinor!)} for it
          </label>
        </div>
      )}
      <button
        type="button"
        className="rs-button rs-button--primary"
        aria-disabled={!isReady || busy || !online}
        aria-describedby={
          isReminded && !isReady ? 'partner-acceptance' : undefined
        }
        onClick={pay}
      >
        Continue to payment
      </button>
      {isReminded && !isReady && (
        <p id="partner-acceptance" role="alert">
          {isAccepted
            ? 'Tick the box to confirm this separate stay, then continue.'
            : 'Tick the box to accept the hotel’s total, then continue.'}
        </p>
      )}
    </>
  );
}

function CancelStay({
  isBlocked,
  isPayable,
  onConfirm,
}: {
  isBlocked: boolean;
  isPayable: boolean;
  onConfirm: (reason: string) => void;
}) {
  const [isOpen, setIsOpen] = useState(false);
  const question = useRef<HTMLHeadingElement>(null);
  const opener = useRef<HTMLButtonElement>(null);
  const reason = useRef<HTMLTextAreaElement>(null);
  const wasOpen = useRef(false);
  useEffect(() => {
    if (isOpen) question.current?.focus();
    else if (wasOpen.current) opener.current?.focus();
    wasOpen.current = isOpen;
  }, [isOpen]);
  if (!isOpen)
    return (
      <button
        ref={opener}
        type="button"
        className="rs-button"
        aria-disabled={isBlocked}
        onClick={() => !isBlocked && setIsOpen(true)}
      >
        Cancel stay
      </button>
    );
  return (
    <div className="partner-cancel">
      <h3 ref={question} tabIndex={-1}>
        Cancel this stay?
      </h3>
      <p>
        This can’t be undone. The hotel decides on a refund under the policy
        above.
        {isPayable && ' Don’t pay on a payment page that is still open.'}
      </p>
      <label>
        Reason (optional)
        <textarea className="rs-field" ref={reason} rows={3} maxLength={500} />
      </label>
      <div className="purchase-actions">
        <button
          type="button"
          className="rs-button"
          onClick={() => setIsOpen(false)}
        >
          Keep stay
        </button>
        <button
          type="button"
          className="rs-button rs-button--danger"
          aria-disabled={isBlocked}
          onClick={() => onConfirm(reason.current!.value.trim())}
        >
          Yes, cancel it
        </button>
      </div>
    </div>
  );
}

/** Browsers fire longer timers at once. */
const MAX_TIMER_MS = 2 ** 31 - 1;

/** Whether a price ran out while the page was open, before Commerce has said so. */
function useHasExpired({ status, expiresAt }: PmsOrder) {
  const deadline =
    status === 'QUOTED' && expiresAt ? Date.parse(expiresAt) : undefined;
  const [expired, setExpired] = useState<number>();
  useEffect(() => {
    if (deadline === undefined) return;
    let timer: ReturnType<typeof setTimeout>;
    const watch = () => {
      const left = Math.max(0, deadline - Date.now());
      timer = setTimeout(
        () => (left > MAX_TIMER_MS ? watch() : setExpired(deadline)),
        Math.min(left, MAX_TIMER_MS),
      );
    };
    watch();
    return () => clearTimeout(timer);
  }, [deadline]);
  return deadline !== undefined && expired === deadline;
}
