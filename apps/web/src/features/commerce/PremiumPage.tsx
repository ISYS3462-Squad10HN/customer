import { useState, useEffect, useSyncExternalStore, useCallback } from 'react';
import type { PortalPageProps } from '../../app/App';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { PremiumMembership } from '../premium/PremiumMembership';
import { createPremiumCheckout } from '../premium/premiumCheckout';
import { membershipView, type Membership } from '../premium/membership';
import { api, isId } from './commerceService';
import { useCommerce, useOnline } from './session';

export function PremiumPage(props: PortalPageProps) {
  const storageKey =
    'roomscanner:demo:premium:' + useCommerce()!.login.customerId;
  const [revision, setRevision] = useState(0);
  useEffect(() => {
    // Discard stale requests and verify the payment again when another tab changes attempts.
    function sync(event: StorageEvent) {
      if (event.key === storageKey || event.key === null)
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
}: PortalPageProps & { storageKey: string }) {
  const { refreshSession } = useCommerce()!;
  const order = new URL(href, location.origin).searchParams.get('paymentId');
  const [membership, setMembership] = useState<Membership>();
  const [verified, setVerified] = useState(false);
  const [declined, setDeclined] = useState(false);
  const { run, busy, error } = useAsyncAction();
  const online = useOnline();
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
        const response = await api<{
          paymentId: string;
          status: string;
          amountUsd: number;
          checkoutUrl: string;
        }>(
          'memberships/premium/checkout',
          signal,
          { returnPath: '/account/premium' },
          attempt,
        );
        if (
          response.amountUsd !== 100 ||
          response.status !== 'REQUIRES_ACTION' ||
          !isId(response.paymentId)
        )
          return 'unavailable';
        if (localStorage.getItem(key) !== attempt) return 'unavailable';
        localStorage.setItem(key + ':payment', response.paymentId);
        navigate('/account/premium?paymentId=' + response.paymentId);
        return 'pending';
      },
    });
  });
  const state = useSyncExternalStore(checkout.subscribe, checkout.getSnapshot);
  const refresh = useCallback(
    (action?: 'confirm' | 'decline') => {
      void run(async (signal) => {
        setVerified(false);
        if (action && isId(order))
          await api('demo/payments/' + order + '/' + action, signal, {
            purpose: 'PREMIUM',
          });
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
            const attempt = checkout.getAttemptKey();
            if (attempt && localStorage.getItem(key + ':payment') === order)
              checkout.paymentFailed(attempt, 'declined');
            setDeclined(true);
          } else setVerified(true);
        }
      });
    },
    [run, checkout, navigate, order, refreshSession, key],
  );
  useEffect(() => {
    refresh();
  }, [refresh]);
  function start(recover = false) {
    if (!online || busy) return;
    void run(async (signal) => {
      await (recover ? checkout.recover(signal) : checkout.start(signal));
    });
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
        onStartCheckout={() => start()}
        onRecoverCheckout={() => start(true)}
        onRefreshMembership={() => refresh()}
      />
      {verified && isId(order) && (
        <div className="purchase-actions">
          <button
            className="rs-button rs-button--primary"
            type="button"
            disabled={busy || !online}
            onClick={() => refresh('confirm')}
          >
            Confirm USD 100 test payment
          </button>
          <button
            type="button"
            className="rs-button"
            disabled={busy || !online}
            onClick={() => refresh('decline')}
          >
            Simulate declined payment
          </button>
        </div>
      )}
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
