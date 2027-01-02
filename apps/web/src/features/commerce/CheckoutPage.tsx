import {
  Component,
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
} from 'react';
import { navigate } from '../../app/navigation';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import {
  checkoutSelection,
  providerRoomsHref,
  roomCheckoutHref,
  watchRoomSelection,
  type Room,
  type RoomDetailOutcome,
  type RoomSelection,
} from '../discovery/roomList';
import {
  CheckoutProgress,
  GuestDetails,
  PriceSummary,
  QuoteCountdown,
  StayOverview,
  StayReceipt,
  type CheckoutStep,
} from './CheckoutSummary';
import type { StayEdits } from './CheckoutGuestEditor';
import './checkout.css';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import type { Booking } from '../trips/model/booking.types';
import type { BookingService } from '../trips/services/bookingService';
import {
  api,
  CheckoutError,
  isId,
  quoteStay,
  recoverOrder,
  stayRequest,
  type Result,
  type Quote,
} from './commerceService';
import { useOnline } from './session';
import {
  CardForm,
  PaymentOptionsStatus,
  PaymentLabel,
  finishCardPayment,
  paymentPending,
  usePaymentConfig,
} from './CardForm';
import { bankCheck } from './stripeCard';
import {
  EmptyState,
  ErrorState,
  LoadingState,
  OfflineState,
  SuccessState,
} from '../../shared/ui/StateView';
import type { Card } from './stripeCard';

const money = (q: Quote) => formatBookingMoney(q.currency, q.amountMinor);
const orderLink = (id: string) => '/trips/' + id;
const demoOutcomes: Record<string, string> = {
  demo_success: 'Approved',
  demo_decline: 'Declined',
  demo_pending: 'Pending confirmation',
  demo_lost: 'Lost response',
};

type QuoteTotal = Pick<Quote, 'currency' | 'amountMinor'>;
type QuoteRequest = {
  key: string;
  refreshOf?: string;
  reprice: boolean;
  previous?: QuoteTotal;
};

function quoteTotal(quote: Quote): QuoteTotal {
  return { currency: quote.currency, amountMinor: quote.amountMinor };
}

function readTotal(value: unknown): QuoteTotal | undefined {
  if (!value || typeof value !== 'object') return undefined;
  const total = value as Partial<QuoteTotal>;
  if (
    (total.currency === 'USD' || total.currency === 'KRW') &&
    typeof total.amountMinor === 'number' &&
    Number.isSafeInteger(total.amountMinor) &&
    total.amountMinor >= 0
  )
    return { currency: total.currency, amountMinor: total.amountMinor };
  return undefined;
}

function readLastTotal(storageKey: string, handle: string | null) {
  try {
    const saved = JSON.parse(sessionStorage.getItem(storageKey) ?? 'null');
    return handle && saved?.quoteId === handle ? readTotal(saved) : undefined;
  } catch {
    return undefined;
  }
}

function readRefreshAttempt(storageKey: string): QuoteRequest | undefined {
  try {
    const saved = JSON.parse(sessionStorage.getItem(storageKey) ?? 'null');
    if (
      isId(saved?.key) &&
      isId(saved.refreshOf) &&
      typeof saved.reprice === 'boolean'
    )
      return {
        key: saved.key,
        refreshOf: saved.refreshOf,
        reprice: saved.reprice,
        previous: readTotal(saved.previous),
      };
  } catch {
    // An unreadable value cannot identify a previous request.
  }
  return undefined;
}

export function PaymentRecovery({
  bookingId,
  service,
  demo,
}: {
  bookingId: string;
  service: BookingService;
  demo: boolean;
}) {
  const { busy, error, run } = useAsyncAction();
  const [order, setOrder] = useState<Booking>();
  const heading = useRef<HTMLHeadingElement>(null);
  const online = useOnline();
  const paymentConfig = usePaymentConfig(demo);
  const publishableKey = paymentConfig.key;
  const checkOrder = useCallback(() => {
    void run(async (signal) => {
      const current = await service.detail(bookingId, signal);
      if (!signal.aborted) setOrder(current);
    });
  }, [bookingId, service, run]);
  useEffect(() => {
    if (online && !busy && !order && error === undefined) checkOrder();
  }, [online, busy, order, error, checkOrder]);
  function confirm() {
    const id = order?.paymentId;
    if (
      !online ||
      busy ||
      !isId(id) ||
      publishableKey === undefined ||
      (!demo && !publishableKey)
    )
      return;
    void run(async (signal) => {
      // A card-form payment resumes the customer's own bank check; only the simulator is confirmed.
      if (publishableKey) {
        const status = await finishCardPayment(
          (secret) => bankCheck(publishableKey, secret),
          id,
          signal,
        );
        if (status !== 'CAPTURED' && status !== 'FAILED')
          throw paymentPending();
      } else if (demo) {
        try {
          await api('demo/payments/' + id + '/confirm', signal, {
            purpose: 'BOOKING',
          });
        } catch (cause) {
          // The simulator may have confirmed the payment before the reply was lost.
          if (!signal.aborted) setOrder(undefined);
          throw cause;
        }
      }
      signal.throwIfAborted();
      navigate(orderLink(bookingId), true);
    });
  }
  return (
    <section className="rs-stay purchase-page">
      <h1 ref={heading} tabIndex={-1}>
        Check your <em>payment</em>
      </h1>
      {busy && <p role="status">Checking your original payment…</p>}
      {!online && <OfflineState>Reconnect to check your payment.</OfflineState>}
      {order && (
        <p>
          {order.roomName} ·{' '}
          {formatBookingMoney(order.currency, order.amountMinor)}
        </p>
      )}
      {order &&
        (order.status === 'RECONCILING_PAYMENT' &&
        order.paymentStatus === 'PROCESSING' ? (
          isId(order.paymentId) ? (
            <div className="purchase-actions">
              <PaymentOptionsStatus config={paymentConfig} />
              {publishableKey !== undefined && (
                <button
                  type="button"
                  className="rs-button rs-button--primary"
                  aria-disabled={!online || busy}
                  onClick={confirm}
                >
                  {publishableKey
                    ? 'Finish bank check'
                    : 'Confirm test payment'}
                </button>
              )}
            </div>
          ) : (
            <p role="alert">
              Payment confirmation details are unavailable. Return to Trips and
              try again.
            </p>
          )
        ) : (
          <p>This order no longer needs payment confirmation.</p>
        ))}
      {error !== undefined && order && <p role="alert">{error}</p>}
      {error !== undefined && !order && (
        <div className="purchase-actions">
          <p role="alert">
            We couldn’t verify your payment status. Check the original order
            again before taking another action.
          </p>
          <button
            type="button"
            className="rs-button rs-button--primary"
            disabled={!online}
            onClick={checkOrder}
          >
            Check order status
          </button>
        </div>
      )}
      <a href={orderLink(bookingId)}>Return to Trips</a>
      <KeepFocus fallback={() => heading.current} />
    </section>
  );
}

/** Outcome of checking the selected room against Discovery; undefined while checking. */
type RoomCheck = RoomDetailOutcome['kind'] | undefined;

function checkoutStorage(customer: string, selection: RoomSelection) {
  return (
    'roomscanner:stay:' +
    customer +
    ':' +
    JSON.stringify(stayRequest(selection))
  );
}

export function CheckoutPage({
  href,
  customer,
  demo,
}: {
  href: string;
  customer: string;
  demo: boolean;
}) {
  const [selection] = useState(() => checkoutSelection(href));
  const [roomCheck, setRoomCheck] = useState<RoomCheck>();
  // Discovery answers once per watch; a new key starts a fresh check.
  const [checkAttempt, setCheckAttempt] = useState(0);
  const branchTarget = useRef<HTMLElement>(null);
  const [room, setRoom] = useState<Room>();
  const [providerName, setProviderName] = useState<string>();
  useEffect(() => {
    if (!selection) return;
    return watchRoomSelection(
      selection,
      (result) => {
        if (result.kind === 'detail') setRoom(result.room);
        setRoomCheck(result.kind);
      },
      setProviderName,
    );
  }, [selection, checkAttempt]);

  // Select and lock Payment synchronously, even if recovery cannot start offline.
  const [paymentLocked, setPaymentLocked] = useState(() =>
    Boolean(
      selection && sessionStorage.getItem(checkoutStorage(customer, selection)),
    ),
  );
  const editReturn = new URL(href, location.origin).hash;
  const [step, setStep] = useState<CheckoutStep>(() =>
    paymentLocked ? 2 : editReturn === '#checkout-guests' ? 1 : 0,
  );
  const [reached, setReached] = useState<CheckoutStep>(step);
  const [direction, setDirection] = useState<'forward' | 'back'>('forward');
  const activePanel = useRef<HTMLDivElement>(null);
  const focusNext = useRef(
    editReturn === '#checkout-stay' || editReturn === '#checkout-guests',
  );
  const lockPayment = useCallback((locked: boolean) => {
    setPaymentLocked(locked);
    if (locked) {
      setReached(2);
      setStep(2);
    }
  }, []);

  function editSelection(edits: StayEdits, returnTo: 'stay' | 'guests') {
    if (!selection || paymentLocked) return;
    const criteria = { ...selection.criteria, ...edits };
    const updated = roomCheckoutHref({ ...selection, criteria });
    if (!updated || roomCheckoutHref(selection) === updated) return;
    // Replace this checkout entry, not the previous Discovery page. A changed request
    // remounts QuoteReview: no stale total, consent, card or pending request carries over.
    navigate(updated + '#checkout-' + returnTo, true);
  }

  function showStep(next: CheckoutStep) {
    if (next === step || (paymentLocked && next !== 2)) return;
    focusNext.current = true;
    setDirection(next < step ? 'back' : 'forward');
    setStep(next);
    if (next > reached) setReached(next);
  }

  const lastStep = useRef(step);
  useLayoutEffect(() => {
    if (!focusNext.current && lastStep.current === step) return;
    lastStep.current = step;
    focusNext.current = false;
    const panel = activePanel.current;
    const heading = panel?.querySelector<HTMLElement>('h2[tabindex]');
    (heading ?? panel)?.focus();
  }, [step]);

  return (
    <section className="rs-stay purchase-page stay-checkout">
      <header className="checkout-heading">
        <h1>Checkout</h1>
        {selection && (
          <CheckoutProgress
            current={step}
            reached={reached}
            locked={paymentLocked}
            onStep={showStep}
          />
        )}
      </header>
      {selection ? (
        <div
          className="checkout-flow"
          data-with-receipt={step !== 0 || undefined}
        >
          {step !== 0 && (
            <StayReceipt
              selection={selection}
              room={room}
              providerName={providerName}
            />
          )}
          <div
            id="checkout-stay"
            className="checkout-stage"
            hidden={step !== 0}
            ref={step === 0 ? activePanel : undefined}
            data-direction={direction}
          >
            <StayOverview
              selection={selection}
              room={room}
              providerName={providerName}
              onEdit={
                !paymentLocked
                  ? (edits) => editSelection(edits, 'stay')
                  : undefined
              }
            />
            <div className="checkout-stage-actions">
              <button
                className="rs-button rs-button--primary"
                type="button"
                onClick={() => showStep(1)}
              >
                Continue to guests
              </button>
            </div>
          </div>
          <div
            id="checkout-guests"
            className="checkout-stage"
            hidden={step !== 1}
            ref={step === 1 ? activePanel : undefined}
            data-direction={direction}
          >
            <GuestDetails
              selection={selection}
              roomName={room?.roomName}
              onEdit={
                !paymentLocked
                  ? (edits) => editSelection(edits, 'guests')
                  : undefined
              }
            />
            <div className="checkout-stage-actions">
              <button
                className="rs-button checkout-secondary"
                type="button"
                onClick={() => showStep(0)}
              >
                Back
              </button>
              <button
                className="rs-button rs-button--primary"
                type="button"
                onClick={() => showStep(2)}
              >
                Confirm guests and continue
              </button>
            </div>
          </div>
          <div
            className="checkout-stage checkout-main"
            id="checkout-payment"
            hidden={step !== 2}
            ref={step === 2 ? activePanel : undefined}
            data-direction={direction}
            tabIndex={-1}
            aria-label="Payment and total"
          >
            {reached === 2 && (
              <QuoteReview
                selection={selection}
                customer={customer}
                demo={demo}
                retried={checkAttempt > 0}
                branchTarget={branchTarget}
                onPaymentLock={lockPayment}
                branchCheck={
                  selection.branchId && roomCheck !== 'detail' ? (
                    <BranchCheck
                      outcome={roomCheck}
                      alternateRooms={providerRoomsHref(
                        selection.providerId,
                        selection.criteria,
                      )!}
                      retried={checkAttempt > 0}
                      focusTargetRef={branchTarget}
                      onRetry={() => {
                        setRoomCheck(undefined);
                        setCheckAttempt((attempt) => attempt + 1);
                      }}
                    />
                  ) : null
                }
              />
            )}
          </div>
        </div>
      ) : (
        <EmptyState
          title="Choose a stay"
          action={
            <a className="rs-button rs-button--primary" href="/search">
              Find a room
            </a>
          }
        >
          Choose valid dates and no more rooms than guests.
        </EmptyState>
      )}
    </section>
  );
}

/** A branch-scoped stay can only be priced once Discovery confirms the room is still there. */
function BranchCheck({
  outcome,
  alternateRooms,
  retried,
  focusTargetRef,
  onRetry,
}: {
  outcome: RoomCheck;
  alternateRooms: string;
  retried: boolean;
  focusTargetRef: React.RefObject<HTMLElement | null>;
  onRetry: () => void;
}) {
  const checking = outcome === undefined;
  if (checking && !retried)
    return (
      <section
        className="purchase-summary"
        aria-label="Confirming the selected branch"
        tabIndex={-1}
        ref={(node) => {
          focusTargetRef.current = node;
        }}
      >
        <LoadingState label="Confirming the selected branch…" />
      </section>
    );
  // The button stays mounted while a retry runs, so keyboard focus stays on it. The
  // section is not busy, so its status is read while the check runs.
  if (checking || outcome === 'unavailable')
    return (
      <section className="purchase-summary">
        <p role={checking ? 'status' : 'alert'}>
          {checking
            ? 'Confirming the selected branch…'
            : 'We couldn’t confirm this room right now.'}
        </p>
        <button
          className="rs-button"
          type="button"
          aria-disabled={checking}
          ref={(node) => {
            focusTargetRef.current = node;
          }}
          onClick={checking ? undefined : onRetry}
        >
          Check the room again
        </button>
      </section>
    );
  return (
    <section className="purchase-summary">
      <p role="alert">
        {outcome === 'branchChanged'
          ? 'This room is now listed under another branch. Choose it again to see its current price.'
          : 'This room is no longer available for these dates.'}
      </p>
      <a
        className="rs-button rs-button--primary"
        href={alternateRooms}
        ref={(node) => {
          focusTargetRef.current = node;
        }}
      >
        Find a room
      </a>
    </section>
  );
}

/** Shows a new total to keyboard users, unless they have moved on to another control. */
function focusTotal(total: HTMLElement | null, step: HTMLElement | null) {
  const active = document.activeElement;
  if (active === document.body || active === step) total?.focus();
}

/**
 * Moves focus to the fallback when an update removes the control that held it.
 * A class, because only getSnapshotBeforeUpdate sees focus before the update; page load is not one.
 */
class KeepFocus extends Component<{
  fallback: () => HTMLElement | null;
}> {
  getSnapshotBeforeUpdate() {
    return document.activeElement !== document.body;
  }
  componentDidUpdate(_props: unknown, _state: unknown, heldFocus: boolean) {
    if (heldFocus && document.activeElement === document.body)
      this.props.fallback()?.focus();
  }
  render() {
    return null;
  }
}

function QuoteReview({
  selection,
  customer,
  demo,
  retried,
  branchTarget,
  branchCheck,
  onPaymentLock,
}: {
  selection: RoomSelection;
  customer: string;
  demo: boolean;
  retried: boolean;
  branchTarget: React.RefObject<HTMLElement | null>;
  branchCheck: React.ReactElement | null;
  onPaymentLock: (locked: boolean) => void;
}) {
  const canQuote = !branchCheck;
  const [waitingForBranch, setWaitingForBranch] = useState(false);
  const storage = checkoutStorage(customer, selection);
  const refreshStorage = storage + ':refresh';
  const totalStorage = storage + ':lastTotal';
  const { run, busy, error } = useAsyncAction();
  const online = useOnline();
  const [quote, setQuote] = useState<Quote>();
  const [previous, setPrevious] = useState<QuoteTotal>();
  const [accepted, setAccepted] = useState<string>();
  const acceptBox = useRef<HTMLInputElement>(null);
  const [expired, setExpired] = useState(false);
  const [quoteUnverified, setQuoteUnverified] = useState(false);
  const [token, setToken] = useState('demo_success');
  const paymentConfig = usePaymentConfig(demo);
  const publishableKey = paymentConfig.key;
  const [card, setCard] = useState<Card>();
  const [pending, setPending] = useState(() =>
    Boolean(sessionStorage.getItem(storage)),
  );
  const [booking, setBooking] = useState<
    Pick<Result, 'bookingId' | 'paymentStatus'> & { status?: string }
  >();
  const [paying, setPaying] = useState(false);
  useLayoutEffect(() => {
    onPaymentLock(paying || pending);
  }, [onPaymentLock, paying, pending]);
  const [message, setMessage] = useState('');
  const [needsAcceptance, setNeedsAcceptance] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);
  const stepHeading = useRef<HTMLHeadingElement>(null);
  const quoteRequest = useRef<QuoteRequest | null>(null);

  useEffect(() => {
    if (!quote) return;
    function expire() {
      setExpired(true);
      setAccepted(undefined);
      setMessage('This quote expired.');
    }
    const delay = Date.parse(quote.expiresAt) - Date.now();
    const timer = setTimeout(expire, Math.max(0, delay));
    if (previous) focusTotal(heading.current, stepHeading.current);
    return () => clearTimeout(timer);
  }, [quote, previous]);

  const recover = useCallback(
    async (id: string, signal: AbortSignal) => {
      setPending(true);
      const result = demo
        ? await api<Result>(
            'demo/recover?quoteId=' + encodeURIComponent(id),
            signal,
          )
        : await recoverOrder(id, signal);
      if (!isId(result.bookingId))
        throw new Error('We could not verify your original order yet.');
      setBooking(result);
      return result;
    },
    [demo],
  );

  const load = useCallback(
    (quote?: Quote, reprice = false, retryFailed = false) => {
      void run(async (signal) => {
        setAccepted(undefined);
        setNeedsAcceptance(false);
        setMessage('');
        const saved = sessionStorage.getItem(storage);
        const persisted = readRefreshAttempt(refreshStorage);
        const matchingRefresh =
          !demo && saved && persisted?.refreshOf === saved;
        // Never start a separate intent when the handle of the interrupted payment was lost.
        if (retryFailed && !saved)
          throw new Error(
            'Check the original order in Trips before trying again.',
          );
        if (saved && !retryFailed) {
          try {
            const recovered = await recover(saved, signal);
            // A failed prior booking is not proof the pending replacement quote was lost.
            // Resume only the previously requested quote; do not create another payment.
            if (!matchingRefresh || recovered.paymentStatus !== 'FAILED') {
              if (demo || recovered.paymentStatus !== 'FAILED')
                sessionStorage.removeItem(refreshStorage);
              return;
            }
          } catch (cause) {
            if (!(cause instanceof CheckoutError)) throw cause;
            // A missing route or a quote owned by someone else proves nothing about payment.
            const unclaimed =
              cause.status === 404 && cause.code === 'NOT_FOUND';
            const demoRetry =
              demo &&
              ((cause.status === 402 && cause.code === 'PAYMENT_DECLINED') ||
                (cause.status === 409 && cause.code === 'QUOTE_EXPIRED'));
            if (!unclaimed && !demoRetry) throw cause;
            if (cause.status === 402) setMessage(cause.message);
          }
        }
        // Discovery gates fresh prices, never an existing payment lookup.
        if (!canQuote) {
          setWaitingForBranch(true);
          return;
        }
        setWaitingForBranch(false);
        // An interrupted request can still claim the intent after a 404. Refresh
        // under the original handle so the server serializes the two operations.
        const attempt = (quoteRequest.current ??= (matchingRefresh ||
        (!saved && !quote && !retryFailed)
          ? persisted
          : undefined) ?? {
          key: crypto.randomUUID(),
          refreshOf: saved ?? quote?.quoteId,
          reprice,
          previous: quote
            ? quoteTotal(quote)
            : readLastTotal(totalStorage, saved),
        });
        if (attempt.refreshOf)
          sessionStorage.setItem(refreshStorage, JSON.stringify(attempt));
        setQuoteUnverified(true);
        let replacement: Quote;
        try {
          replacement = await quoteStay(
            selection,
            attempt.key,
            signal,
            attempt.refreshOf,
            attempt.reprice,
          );
        } catch (cause) {
          if (
            attempt.refreshOf &&
            cause instanceof CheckoutError &&
            cause.status === 409 &&
            cause.code === 'CHECKOUT_IN_PROGRESS'
          ) {
            // Another tab claimed this intent. Recover it instead of refreshing again.
            sessionStorage.setItem(storage, attempt.refreshOf);
            sessionStorage.removeItem(refreshStorage);
            quoteRequest.current = null;
            setBooking(undefined);
            await recover(attempt.refreshOf, signal);
            return;
          }
          throw cause;
        }
        // Signed checkout replays the same replacement terms after reload.
        if (demo) sessionStorage.removeItem(refreshStorage);
        quoteRequest.current = null;
        setQuoteUnverified(false);
        if (saved) {
          sessionStorage.removeItem(storage);
          setPending(false);
          setBooking(undefined);
        }
        setPrevious(
          attempt.previous ?? (quote ? quoteTotal(quote) : undefined),
        );
        setQuote(replacement);
        setExpired(false);
      });
    },
    [
      run,
      selection,
      storage,
      refreshStorage,
      totalStorage,
      canQuote,
      demo,
      recover,
    ],
  );
  useEffect(() => {
    // A failed recovery can still have a saved replacement request awaiting Discovery.
    const resumeFailed =
      waitingForBranch && booking?.paymentStatus === 'FAILED';
    if (
      online &&
      !quote &&
      (!booking || resumeFailed) &&
      (!waitingForBranch || canQuote)
    )
      load();
  }, [load, online, quote, booking, waitingForBranch, canQuote]);

  function submit() {
    if (
      quote &&
      online &&
      !busy &&
      !quoteUnverified &&
      accepted !== quote.quoteId
    ) {
      setNeedsAcceptance(true);
      acceptBox.current?.focus();
      return;
    }
    if (
      !quote ||
      busy ||
      quoteUnverified ||
      accepted !== quote.quoteId ||
      Date.parse(quote.expiresAt) <= Date.now() ||
      pending ||
      !online
    )
      return;
    if ((!demo || publishableKey !== null) && !card) return;
    setPaying(true);
    void run(async (signal) => {
      // Card details are checked by Stripe before anything is sent; a rejection charges nothing.
      const paymentMethodToken = card ? await card.token() : token;
      signal.throwIfAborted();
      // Save the opaque quote handle and display-only total before sending. Never persist the card.
      sessionStorage.setItem(storage, quote.quoteId);
      if (demo) sessionStorage.removeItem(refreshStorage);
      else
        sessionStorage.setItem(
          totalStorage,
          JSON.stringify({ quoteId: quote.quoteId, ...quoteTotal(quote) }),
        );
      setPending(true);
      setMessage('');
      try {
        const result = await api<Result>(
          'bookings',
          signal,
          {
            ...stayRequest(selection),
            acceptedQuoteId: quote.quoteId,
            paymentMethodToken,
          },
          crypto.randomUUID(),
        );
        if (!isId(result.bookingId) || !isId(result.paymentId))
          throw new Error(
            'Order confirmation is incomplete. Check the original payment.',
          );
        sessionStorage.removeItem(refreshStorage);
        // The order page shows the status the server recorded, including an unfinished bank check.
        if (card && result.paymentStatus !== 'CAPTURED')
          await finishCardPayment(
            card.challenge,
            result.paymentId,
            signal,
          ).catch(() => undefined);
        signal.throwIfAborted();
        navigate(orderLink(result.bookingId));
      } catch (cause) {
        const declined =
          cause instanceof CheckoutError &&
          cause.status === 402 &&
          cause.code === 'PAYMENT_DECLINED';
        if (!demo && declined) {
          sessionStorage.removeItem(refreshStorage);
          setAccepted(undefined);
          setMessage(cause.message);
          await recover(quote.quoteId, signal);
          return;
        }
        // Only the declared refusal/status pair can invalidate accepted
        // terms. A lost gateway answer can carry a contradictory error body.
        const quoteRefused =
          cause instanceof CheckoutError &&
          cause.status === 409 &&
          ['PRICE_CHANGED', 'QUOTE_EXPIRED'].includes(cause.code);
        const validationRefused =
          cause instanceof CheckoutError &&
          ((cause.status === 400 && cause.code === 'VALIDATION_FAILED') ||
            (cause.status === 422 && cause.code === 'ROOM_UNAVAILABLE'));
        if (
          cause instanceof CheckoutError &&
          (quoteRefused || validationRefused || (demo && declined))
        ) {
          if (demo) sessionStorage.removeItem(storage);
          else {
            // A rejected submission did not authorize another charge. Request new
            // terms for the same intent on explicit refresh or reload, and retain
            // the previous total for the customer's next acceptance.
            const refresh: QuoteRequest = {
              key: crypto.randomUUID(),
              refreshOf: quote.quoteId,
              reprice: false,
              previous: quoteTotal(quote),
            };
            quoteRequest.current = null;
            sessionStorage.setItem(refreshStorage, JSON.stringify(refresh));
          }
          setPending(false);
          setAccepted(undefined);
          setMessage(cause.message);
          if (cause.status !== 402) setExpired(true);
        } else {
          if (
            cause instanceof CheckoutError &&
            ([400, 402, 404, 422].includes(cause.status) ||
              ['PRICE_CHANGED', 'QUOTE_EXPIRED', 'OWNER_UNAVAILABLE'].includes(
                cause.code,
              ))
          )
            throw new Error(
              'We could not verify the payment response. Check the original order before trying again.',
            );
          throw cause;
        }
      }
    }).finally(() => setPaying(false));
  }

  // A successful retry removes the focused button; continue from the summary once it renders.
  const focusSummary = useRef(false);
  useEffect(() => {
    if (!canQuote) focusSummary.current = retried;
    else if (focusSummary.current && quote) {
      focusSummary.current = false;
      focusTotal(heading.current, stepHeading.current);
    }
  }, [retried, canQuote, quote]);

  const mustRefresh = expired || quoteUnverified;
  const paymentBlock = !online
    ? 'Reconnect before paying.'
    : paying
      ? 'Checking your payment. Keep this page open.'
      : quoteUnverified
        ? 'Verify the latest price before paying.'
        : accepted !== quote?.quoteId
          ? 'Accept the total before paying.'
          : publishableKey !== null && !card
            ? 'Wait for payment options or retry if they did not load.'
            : undefined;
  const refresh = quote && !booking && !pending && (
    <button
      className={
        mustRefresh
          ? 'rs-button rs-button--primary'
          : 'rs-button checkout-secondary'
      }
      aria-disabled={busy || !online}
      type="button"
      onClick={() => {
        if (!busy && online) load(quote);
      }}
    >
      Refresh quote
    </button>
  );

  const payment = (
    <>
      {quote && !booking && !pending && (
        <PriceSummary quote={quote} previous={previous} heading={heading}>
          {quoteUnverified ? (
            <p role="status">
              {busy
                ? 'Checking for an updated quote…'
                : 'Refresh to verify the latest price before paying.'}
            </p>
          ) : expired ? (
            <p role="status">
              Refresh to check availability and review the latest price.
            </p>
          ) : (
            <QuoteCountdown key={quote.expiresAt} expiresAt={quote.expiresAt} />
          )}
          {!mustRefresh && refresh}
          {mustRefresh && !online && (
            <OfflineState>Reconnect to refresh your quote.</OfflineState>
          )}
        </PriceSummary>
      )}
      {/* Not busy: the payment messages inside must be read while a request runs. */}
      <section className="purchase-summary checkout-payment">
        <h2 tabIndex={-1} ref={stepHeading}>
          {booking
            ? 'Your order'
            : pending
              ? 'Checking your payment'
              : 'Payment'}
        </h2>
        {booking?.status === 'CONFIRMED' ? (
          <SuccessState
            title="Stay confirmed"
            action={
              <a
                className="rs-button rs-button--primary"
                href={orderLink(booking.bookingId)}
              >
                View order status
              </a>
            }
          >
            The hotel confirmed your stay. See the latest details in Trips.
          </SuccessState>
        ) : booking ? (
          <>
            {booking.paymentStatus === 'FAILED' ? (
              <p role="alert">
                {message ||
                  'Your payment failed. Check your original order before trying again.'}
              </p>
            ) : (
              <p>
                This stay has an existing order. Check its payment and booking
                status in Trips.
              </p>
            )}
            <a
              className="rs-button rs-button--primary"
              href={orderLink(booking.bookingId)}
            >
              View order status
            </a>
            {booking.paymentStatus === 'FAILED' && canQuote && (
              <button
                className="rs-button"
                type="button"
                disabled={busy || !online}
                onClick={() => load(quote, false, true)}
              >
                Review a new quote
              </button>
            )}
          </>
        ) : pending && !paying ? (
          <>
            <p role="status">
              {online
                ? 'Payment may still be processing. Check this order before taking another action.'
                : 'Reconnect to check your original order. We won’t send another payment.'}
            </p>
            <button
              type="button"
              className="rs-button"
              aria-disabled={busy || !online}
              onClick={() => {
                if (!busy && online) load(quote);
              }}
            >
              Recover original order
            </button>
          </>
        ) : quote && expired ? null : quote ? (
          <>
            {publishableKey === undefined ? (
              <PaymentOptionsStatus config={paymentConfig} />
            ) : publishableKey ? (
              <CardForm
                presentation="checkout"
                publishableKey={publishableKey}
                amountMinor={quote.amountMinor}
                currency={quote.currency}
                onCard={setCard}
              />
            ) : demo ? (
              <p>Simulated payment · No real charge</p>
            ) : null}
            {demo && (
              <details className="checkout-demo">
                <summary>
                  Demo options
                  {publishableKey === null && ` · ${demoOutcomes[token]}`}
                </summary>
                {publishableKey === null && (
                  <label>
                    Payment outcome
                    <select
                      className="rs-field"
                      value={token}
                      onChange={(event) => setToken(event.target.value)}
                    >
                      {Object.entries(demoOutcomes).map(([value, label]) => (
                        <option key={value} value={value}>
                          {label}
                        </option>
                      ))}
                    </select>
                  </label>
                )}
                <button
                  className="purchase-link"
                  type="button"
                  disabled={busy || !online || quoteUnverified}
                  onClick={() => load(quote, true)}
                >
                  Simulate price change
                </button>
              </details>
            )}
            <div className="checkout-terms">
              <strong>Booking and cancellation</strong>
              <p>
                Payment does not guarantee confirmation. The hotel must approve
                your stay. Check Trips for cancellation options.
              </p>
            </div>
            <label className="rs-choice checkout-accept-total">
              <input
                ref={acceptBox}
                type="checkbox"
                checked={accepted === quote.quoteId}
                disabled={busy || quoteUnverified}
                aria-invalid={needsAcceptance || undefined}
                aria-describedby={
                  needsAcceptance ? 'checkout-acceptance' : undefined
                }
                onChange={(event) => {
                  setNeedsAcceptance(false);
                  setAccepted(event.target.checked ? quote.quoteId : undefined);
                }}
              />
              I agree to pay {money(quote)} and accept the booking and
              cancellation terms above.
            </label>
            {needsAcceptance && (
              <p id="checkout-acceptance" role="alert">
                Tick the box to accept the total and booking terms, then pay.
              </p>
            )}
            {!online && <OfflineState>Reconnect before paying.</OfflineState>}
            {paymentBlock && online && (
              <p id="checkout-payment-block" role="status">
                {paymentBlock}
              </p>
            )}
            <div className="checkout-submit rs-book-bar">
              <span className="rs-figure rs-digits" aria-hidden="true">
                <span className="rs-figure__label">Total</span>
                <strong className="rs-figure__value">{money(quote)}</strong>
              </span>
              <button
                className="rs-button rs-button--primary"
                aria-disabled={
                  accepted !== quote.quoteId ||
                  busy ||
                  !online ||
                  quoteUnverified ||
                  (publishableKey !== null && !card)
                }
                aria-describedby={
                  needsAcceptance
                    ? 'checkout-acceptance'
                    : paymentBlock && online
                      ? 'checkout-payment-block'
                      : undefined
                }
                type="button"
                onClick={submit}
              >
                <PaymentLabel label={`Pay ${money(quote)}`} paying={paying} />
              </button>
            </div>
          </>
        ) : busy ? (
          <LoadingState label="Checking availability and price…" />
        ) : !online ? (
          <OfflineState>Reconnect to see the latest price.</OfflineState>
        ) : (
          <ErrorState
            title="Price unavailable"
            action={
              <button
                className="rs-button rs-button--primary"
                type="button"
                onClick={() => load()}
              >
                Retry quote
              </button>
            }
          >
            {error || 'Check availability and price again before paying.'}
          </ErrorState>
        )}
        {message && !pending && !booking && <p role="alert">{message}</p>}
        {error && (quote || pending || booking) && <p role="alert">{error}</p>}
        {mustRefresh && refresh}
      </section>
    </>
  );
  return (
    <>
      {waitingForBranch && branchCheck ? branchCheck : payment}
      <KeepFocus fallback={() => stepHeading.current ?? branchTarget.current} />
    </>
  );
}
