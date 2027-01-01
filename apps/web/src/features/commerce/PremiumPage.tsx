import {
  useState,
  useEffect,
  useRef,
  useSyncExternalStore,
  useCallback,
} from 'react';
import type { PortalPageProps } from '../../app/App';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { PremiumMembership } from '../premium/PremiumMembership';
import { createPremiumCheckout } from '../premium/premiumCheckout';
import { membershipView, type Membership } from '../premium/membership';
import { useMembershipTime } from '../premium/useMembershipTime';
import {
  CardForm,
  PaymentOptionsStatus,
  PaymentLabel,
  finishCardPayment,
  usePaymentConfig,
  type PaymentConfig,
} from './CardForm';
import { api, CheckoutError, isId } from './commerceService';
import { bankCheck, type Card } from './stripeCard';
import { useCommerce, useOnline } from './session';

type PremiumPageProps = PortalPageProps & {
  demo?: boolean;
  origin?: string;
  config?: PaymentConfig;
};

export function PremiumPage(props: PremiumPageProps) {
  const storageKey =
    (props.demo === false
      ? 'roomscanner:premium:'
      : 'roomscanner:demo:premium:') + useCommerce()!.customerId;
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    // Discard stale requests and verify the payment again when another tab changes attempts.
    function sync(event: StorageEvent) {
      if (
        event.key === storageKey ||
        event.key === storageKey + ':payment' ||
        event.key === null
      )
        setRevision((current) => current + 1);
    }
    window.addEventListener('storage', sync);
    return () => window.removeEventListener('storage', sync);
  }, [storageKey]);
  return (
    <PremiumPurchase
      key={props.href + ':' + revision}
      storageKey={storageKey}
      {...props}
    />
  );
}

function PremiumPurchase({
  href,
  navigate,
  storageKey: key,
  demo = true,
  origin,
  config,
}: PremiumPageProps & { storageKey: string }) {
  const { refreshSession } = useCommerce()!;
  const returnUrl = new URL(href, location.origin);
  const requestedOrder = returnUrl.searchParams.get('paymentId');
  const [terminalDecline, setTerminalDecline] = useState<string | null>(null);
  const boundOrder = useCallback(
    (id: string | null) => {
      if (!isId(id)) return false;
      if (demo) return true;
      try {
        return (
          localStorage.getItem(key + ':payment') === id &&
          Boolean(localStorage.getItem(key))
        );
      } catch {
        return false;
      }
    },
    [demo, key],
  );
  const order =
    demo ||
    (returnUrl.searchParams.size === 1 &&
      !returnUrl.hash &&
      boundOrder(requestedOrder))
      ? requestedOrder
      : null;
  const invalidReturn =
    !demo &&
    (returnUrl.searchParams.size > 0 || Boolean(returnUrl.hash)) &&
    !order &&
    (!requestedOrder || terminalDecline !== requestedOrder);
  const [membership, setMembership] = useState<Membership>();
  const [paymentState, setPaymentState] = useState<
    'ready' | 'pending' | 'declined'
  >();
  const declined = paymentState === 'declined';
  const verified = paymentState === 'ready';
  const { run, busy, error } = useAsyncAction();
  const online = useOnline();
  const localConfig = usePaymentConfig(demo, !config, !demo);
  const paymentConfig = config ?? localConfig;
  const membershipTime = useMembershipTime(
    Date.parse(membership?.validUntil ?? ''),
    Date.parse(membership?.startedAt ?? ''),
  );
  const standard =
    membership &&
    membershipView(membership, membershipTime)?.tier === 'Standard';
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  const publishableKey =
    demo || (origin === location.origin && !paymentConfig.failed)
      ? paymentConfig.key
      : undefined;
  const mayStart =
    demo || Boolean(publishableKey && origin === location.origin);
  let recoveryId: string | null = null;
  if (!demo && !mayStart && !order && !invalidReturn) {
    try {
      const saved = localStorage.getItem(key + ':payment');
      if (boundOrder(saved)) recoveryId = saved;
    } catch {
      /* Unreadable storage cannot select a payment. */
    }
  }

  const [card, setCard] = useState<Card>();
  const buyButton = useRef<HTMLButtonElement>(null);
  const paymentButton = useRef<HTMLButtonElement>(null);
  const paymentStarted = useRef(false);
  const [checkout] = useState(() => {
    return createPremiumCheckout({
      readKey: () => localStorage.getItem(key),
      saveKey: (value) => {
        localStorage.removeItem(key + ':payment');
        if (value) localStorage.setItem(key, value);
        else localStorage.removeItem(key);
      },
      async request(attempt, signal) {
        if (!signal) return 'unavailable';
        type CheckoutResult = {
          paymentId: string;
          status: string;
          amountUsd: number;
          checkoutUrl: string;
        };
        let response: CheckoutResult;
        try {
          response = await api<CheckoutResult>(
            'memberships/premium/checkout',
            signal,
            { returnPath: '/account/premium' },
            attempt,
          );
        } catch (cause) {
          if (
            !demo &&
            cause instanceof CheckoutError &&
            cause.status === 402 &&
            cause.code === 'PAYMENT_FAILED'
          )
            return 'declined';
          throw cause;
        }
        if (
          response.amountUsd !== 100 ||
          response.status !== 'REQUIRES_ACTION' ||
          !isId(response.paymentId)
        )
          return 'unavailable';
        if (!demo) {
          const target = new URL(response.checkoutUrl);
          if (
            !origin ||
            origin !== location.origin ||
            target.protocol !== 'https:' ||
            target.origin !== origin ||
            target.username ||
            target.password ||
            target.hash ||
            target.pathname !== '/account/premium' ||
            target.searchParams.size !== 1 ||
            target.searchParams.get('paymentId') !== response.paymentId
          )
            return 'unavailable';
        }
        if (localStorage.getItem(key) !== attempt) return 'unavailable';
        localStorage.setItem(key + ':payment', response.paymentId);
        navigate('/account/premium?paymentId=' + response.paymentId);
        return 'pending';
      },
    });
  });
  const state = useSyncExternalStore(checkout.subscribe, checkout.getSnapshot);
  const refresh = useCallback(
    (pay?: (order: string, signal: AbortSignal) => Promise<unknown>) => {
      return run(async (signal) => {
        // Keep the card frame until tokenization finishes.
        if (!pay) setPaymentState(undefined);
        paymentStarted.current = pay !== undefined;
        if (pay && isId(order)) {
          if (!boundOrder(order))
            throw new Error('This Premium payment could not be verified.');
          await pay(order, signal);
        }
        const account = await api<Membership>('memberships/me', signal);
        if (
          !['STANDARD', 'PREMIUM'].includes(account.tier) ||
          !['ACTIVE', 'EXPIRED'].includes(account.status)
        )
          throw new Error('Membership status could not be verified.');
        setMembership(account);
        checkout.membershipChecked(account, Date.now());
        if (membershipView(account, Date.now())?.allowsEvents && order) {
          await refreshSession();
          signal.throwIfAborted();
          navigate('/account/premium', true);
        } else if (isId(order)) {
          const payment = await api<{
            paymentId: string;
            purpose: string;
            status: string;
            amountUsd: number;
            currency: string;
            amountMinor: number;
            cardAttemptPending: boolean;
          }>('payments/' + order, signal);
          if (
            payment.paymentId !== order ||
            payment.purpose !== 'PREMIUM' ||
            !['REQUIRES_ACTION', 'FAILED'].includes(payment.status) ||
            payment.amountUsd !== 100 ||
            payment.currency !== 'USD' ||
            payment.amountMinor !== 10000
          )
            throw new Error('This Premium payment could not be verified.');
          if (payment.status === 'FAILED') {
            if (!demo) setTerminalDecline(order);
            const attempt = checkout.getAttemptKey();
            if (attempt && localStorage.getItem(key + ':payment') === order)
              checkout.paymentFailed(attempt, 'declined');
            setPaymentState('declined');
          } else if (typeof payment.cardAttemptPending === 'boolean') {
            setPaymentState(payment.cardAttemptPending ? 'pending' : 'ready');
          } else throw new Error('This Premium payment could not be verified.');
        }
      });
    },
    [
      run,
      checkout,
      navigate,
      order,
      refreshSession,
      key,
      boundOrder,
      demo,
      setTerminalDecline,
    ],
  );
  useEffect(() => {
    refresh();
  }, [refresh]);
  useEffect(() => {
    // A payment result can replace the button that held focus. Never move focus on page load.
    if (busy || !paymentStarted.current) return;
    paymentStarted.current = false;
    if (document.activeElement === document.body)
      (declined ? buyButton : paymentButton).current?.focus();
  }, [declined, busy]);
  const withLock = (action: () => void | Promise<void>) => {
    if (demo) {
      void action();
      return;
    }
    if (!navigator.locks) {
      checkout.pauseForStorageError();
      return;
    }
    void navigator.locks
      .request(key, { ifAvailable: true }, async (lock) => {
        if (!mounted.current) return;
        if (!lock) {
          checkout.syncStoredAttempt();
          void refresh();
          return;
        }
        if (!checkout.syncStoredAttempt()) {
          void refresh();
          return;
        }
        await action();
      })
      .catch(() => checkout.pauseForStorageError());
  };
  const simulate = (action: 'confirm' | 'decline') => () => {
    if (demo)
      void refresh((id, signal) =>
        api('demo/payments/' + id + '/' + action, signal, {
          purpose: 'PREMIUM',
        }),
      );
  };
  const recoverPayment = (
    action: (id: string, signal: AbortSignal) => Promise<unknown>,
  ) =>
    withLock(() =>
      refresh(async (id, signal) => {
        try {
          await action(id, signal);
        } catch (cause) {
          // If the card request never arrived, re-read the order before enabling Pay.
          if (
            !(cause instanceof CheckoutError) ||
            cause.status !== 409 ||
            cause.code !== 'PAYMENT_NOT_STARTED'
          )
            throw cause;
        }
      }),
    );
  function payByCard() {
    if (
      !verified ||
      !card ||
      busy ||
      !online ||
      !publishableKey ||
      invalidReturn
    )
      return;
    withLock(() =>
      refresh(async (id, signal) => {
        const paymentMethodToken = await card.token();
        signal.throwIfAborted();
        if (!boundOrder(id))
          throw new Error('This Premium payment could not be verified.');
        setPaymentState('pending');
        let status: string;
        try {
          ({ status } = await api<{ status: string }>(
            'payments/' + id + '/card',
            signal,
            { paymentMethodToken },
          ));
        } catch (cause) {
          if (
            cause instanceof CheckoutError &&
            cause.status === 400 &&
            cause.code === 'VALIDATION_FAILED'
          )
            setPaymentState('ready');
          throw cause;
        }
        if (status === 'REQUIRES_ACTION')
          await finishCardPayment(card.challenge, id, signal);
      }),
    );
  }
  function start(recover = false) {
    if (
      !online ||
      busy ||
      invalidReturn ||
      (!demo && (!publishableKey || origin !== location.origin))
    )
      return;
    withLock(() =>
      run(async (signal) => {
        if (!demo) {
          try {
            const current = await api<{
              publishableKey: unknown;
              premiumCheckoutOrigin: unknown;
            }>('payments/config', signal);
            if (
              current.publishableKey !== publishableKey ||
              current.premiumCheckoutOrigin !== origin
            )
              throw new Error('Payment configuration changed.');
            signal.throwIfAborted();
          } catch {
            if (!signal.aborted) paymentConfig.retry();
            throw new Error(
              'Card checkout is unavailable. Check payment options before trying again.',
            );
          }
        }
        await (recover ? checkout.recover(signal) : checkout.start(signal));
      }),
    );
  }
  return (
    <section className="rs-stay purchase-page">
      <h1>
        RoomScanner <em>Premium</em>
      </h1>
      <PremiumMembership
        account={
          membership
            ? { status: 'ready', membership }
            : { status: error ? 'unavailable' : 'loading' }
        }
        checkout={
          busy
            ? 'starting'
            : declined && state === 'idle'
              ? 'declined'
              : isId(order) && !declined
                ? 'pending'
                : state
        }
        startButton={buyButton}
        onStartCheckout={invalidReturn || !mayStart ? undefined : () => start()}
        onRecoverCheckout={
          invalidReturn || !mayStart ? undefined : () => start(true)
        }
        onRefreshMembership={() =>
          paymentState === 'pending'
            ? recoverPayment((id, signal) =>
                api('payments/' + id + '/verify', signal, {}),
              )
            : refresh()
        }
      />
      {recoveryId && (
        <a
          className="rs-button"
          href={'/account/premium?paymentId=' + recoveryId}
          onClick={(event) => {
            event.preventDefault();
            if (boundOrder(recoveryId))
              navigate('/account/premium?paymentId=' + recoveryId);
          }}
        >
          Check original payment
        </a>
      )}
      {(demo || standard) &&
        ((!demo && !mayStart) ||
          ((verified || paymentState === 'pending') && isId(order))) && (
          <PaymentOptionsStatus config={paymentConfig} />
        )}
      {paymentState === 'pending' && isId(order) && publishableKey && (
        <button
          ref={paymentButton}
          className="rs-button rs-button--primary"
          type="button"
          aria-disabled={busy || !online}
          onClick={() => {
            if (busy || !online) return;
            recoverPayment((id, signal) =>
              finishCardPayment(
                (secret) => bankCheck(publishableKey, secret),
                id,
                signal,
              ),
            );
          }}
        >
          Finish bank check
        </button>
      )}
      {verified && isId(order) && publishableKey && (
        <div className="purchase-actions">
          <CardForm
            publishableKey={publishableKey}
            amountMinor={10000}
            currency="USD"
            onCard={setCard}
          />
          <div className="checkout-submit rs-book-bar">
            <span className="rs-figure rs-digits" aria-hidden="true">
              <span className="rs-figure__label">Annual total</span>
              <strong className="rs-figure__value">USD 100</strong>
            </span>
            <button
              ref={paymentButton}
              className="rs-button rs-button--primary"
              type="button"
              aria-disabled={!card || busy || !online}
              aria-describedby={
                !card || busy || !online ? 'premium-payment-block' : undefined
              }
              onClick={payByCard}
            >
              <PaymentLabel label="Pay USD 100" paying={busy} />
            </button>
          </div>
          {(!card || busy || !online) && (
            <p id="premium-payment-block" role="status">
              {!online
                ? 'Reconnect before paying.'
                : busy
                  ? 'Checking your payment…'
                  : 'Wait for the secure card form or retry if it did not load.'}
            </p>
          )}
        </div>
      )}
      {demo && verified && isId(order) && publishableKey === null && (
        <div className="purchase-actions">
          <button
            className="rs-button rs-button--primary"
            type="button"
            disabled={busy || !online}
            onClick={simulate('confirm')}
          >
            Confirm USD 100 test payment
          </button>
          <button
            type="button"
            className="rs-button"
            disabled={busy || !online}
            onClick={simulate('decline')}
          >
            Simulate declined payment
          </button>
        </div>
      )}
      {invalidReturn && (
        <p role="alert">
          This Premium payment could not be verified.{' '}
          <a href="/account/premium">View membership</a>.
        </p>
      )}
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
