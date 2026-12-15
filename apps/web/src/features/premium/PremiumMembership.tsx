import { useEffect, useRef, useState } from 'react';
import { membershipView } from './membership';
import type { Membership } from './membership';
import type { CheckoutState } from './premiumCheckout';
import './premium.css';

type MembershipState =
  | { status: 'loading' | 'unavailable' }
  | { status: 'ready'; membership: Membership };

type PremiumMembershipProps = {
  account: MembershipState;
  checkout: CheckoutState;
  now?: number;
  onStartCheckout: () => void;
  onRecoverCheckout?: () => void;
  onRefreshMembership: () => void;
};

const paymentMessages: Record<CheckoutState, string> = {
  idle: '',
  starting: 'Opening secure checkout…',
  pending:
    'Waiting for payment confirmation. Check your membership status before paying again.',
  declined: 'The payment was declined. You can try again when you’re ready.',
  cancelled: 'Checkout was cancelled. You can start again when you’re ready.',
  unavailable:
    'We couldn’t verify checkout. Check your membership status before paying again.',
  'storage-error':
    'Checkout is paused. Another tab may have updated the payment, or browser storage may be unavailable. Reload and check your membership before trying again.',
};

const dateTime = new Intl.DateTimeFormat('en', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'UTC',
});

const maxTimeout = 2_147_483_647;

function useMembershipTime(account: MembershipState, now?: number) {
  const [liveTime, setLiveTime] = useState(Date.now);
  const active =
    account.status === 'ready' &&
    account.membership.tier === 'PREMIUM' &&
    account.membership.status === 'ACTIVE'
      ? account.membership
      : null;
  const start = Date.parse(active?.startedAt ?? '');
  const end = Date.parse(active?.validUntil ?? '');

  useEffect(() => {
    if (now !== undefined || !Number.isFinite(start) || !(start < end)) return;

    let timeout: number | undefined;
    function updateTime() {
      window.clearTimeout(timeout);
      const current = Date.now();
      setLiveTime(current);
      const boundary = current < start ? start : end;
      if (boundary > current) {
        timeout = window.setTimeout(
          updateTime,
          Math.min(boundary - current, maxTimeout),
        );
      }
    }

    updateTime();
    window.addEventListener('focus', updateTime);
    document.addEventListener('visibilitychange', updateTime);
    return () => {
      window.clearTimeout(timeout);
      window.removeEventListener('focus', updateTime);
      document.removeEventListener('visibilitychange', updateTime);
    };
  }, [start, end, now]);

  return now ?? liveTime;
}

export function PremiumMembership({
  account,
  checkout,
  now,
  onStartCheckout,
  onRecoverCheckout,
  onRefreshMembership,
}: PremiumMembershipProps) {
  const observedTime = useMembershipTime(account, now);
  const status = useRef<HTMLDivElement>(null);
  function runAction(action: () => void) {
    // The initiating button may be disabled or removed by this action.
    status.current?.focus();
    action();
  }
  const membership =
    account.status === 'ready'
      ? membershipView(account.membership, observedTime)
      : null;
  const busy = checkout === 'starting';
  const canStart =
    membership?.tier === 'Standard' &&
    !busy &&
    checkout !== 'pending' &&
    checkout !== 'unavailable' &&
    checkout !== 'storage-error';
  const paymentMessage = membership?.allowsEvents
    ? ''
    : paymentMessages[checkout];

  return (
    <section
      className="rs-stay rs-stay-content rs-stay-panel premium-membership"
      aria-label="Premium membership"
    >
      <header>
        <h2 className="rs-stay-title">Premium membership</h2>
        <p>USD 100 for one year. No automatic renewal.</p>
      </header>

      <div
        className="premium-membership__status"
        aria-live="polite"
        tabIndex={-1}
        ref={status}
      >
        {membership ? (
          <>
            <h3>{membership.tier} membership</h3>
            {membership.expired && <p>Your Premium membership has expired.</p>}
            {membership.period && (
              <dl>
                <div>
                  <dt>Premium started</dt>
                  <dd>{dateTime.format(membership.period.start)} UTC</dd>
                </div>
                <div>
                  <dt>
                    Premium {membership.expired ? 'ended' : 'valid until'}
                  </dt>
                  <dd>{dateTime.format(membership.period.end)} UTC</dd>
                </div>
              </dl>
            )}
            <p>
              {membership.allowsEvents
                ? 'Regional events are available.'
                : 'Regional events require active Premium.'}
            </p>
          </>
        ) : (
          <p>
            {account.status === 'loading'
              ? 'Checking membership…'
              : 'We couldn’t load your membership.'}
          </p>
        )}
      </div>

      <div className="rs-stay-actions">
        {membership?.tier !== 'Premium' && (
          <button
            className="rs-button rs-button--primary"
            type="button"
            onClick={() => runAction(onStartCheckout)}
            disabled={!canStart}
          >
            Buy Premium
          </button>
        )}
        {checkout === 'unavailable' &&
          membership?.tier === 'Standard' &&
          onRecoverCheckout && (
            <button
              className="rs-button"
              type="button"
              onClick={() => runAction(onRecoverCheckout)}
            >
              Recover original checkout
            </button>
          )}
        <button
          className="rs-button"
          type="button"
          onClick={() => runAction(onRefreshMembership)}
          disabled={account.status === 'loading' || busy}
        >
          Check membership status
        </button>
      </div>
      <p className="premium-membership__feedback" role="status">
        {paymentMessage}
      </p>
    </section>
  );
}
