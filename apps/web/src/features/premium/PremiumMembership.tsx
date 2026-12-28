import { useLayoutEffect, useRef, type RefObject } from 'react';
import { useMembershipTime } from './useMembershipTime';
import { useOnline } from '../../shared/headless/useOnline';
import {
  LoadingState,
  OfflineState,
  SuccessState,
} from '../../shared/ui/StateView';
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
  startButton?: RefObject<HTMLButtonElement | null>;
  onStartCheckout?: () => void;
  onRecoverCheckout?: () => void;
  onRefreshMembership: () => void;
};

const paymentMessages: Record<CheckoutState, string> = {
  idle: '',
  starting: 'Opening secure checkout…',
  pending:
    'Waiting for payment confirmation. Check your membership status before paying again.',
  declined: 'The payment was declined. You can try again when you’re ready.',
  'expired-card': 'Your card has expired. Please use another card.',
  'insufficient-funds':
    'Your card has insufficient funds. Please use another card or check your balance.',
  cancelled: 'Checkout was cancelled. You can start again when you’re ready.',
  unavailable:
    'We couldn’t verify checkout. Check your membership status before paying again.',
  'storage-error':
    'Checkout is paused. Another tab may have updated the payment, or browser storage may be unavailable. Reload and check your membership before trying again.',
};

const failedCheckouts: ReadonlySet<CheckoutState> = new Set([
  'declined',
  'expired-card',
  'insufficient-funds',
  'unavailable',
  'storage-error',
]);

const dateTime = new Intl.DateTimeFormat('en', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'UTC',
});

function useAccountTime(account: MembershipState, now?: number) {
  const active =
    account.status === 'ready' &&
    account.membership.tier === 'PREMIUM' &&
    account.membership.status === 'ACTIVE'
      ? account.membership
      : null;
  const start = Date.parse(active?.startedAt ?? '');
  const end = Date.parse(active?.validUntil ?? '');

  return useMembershipTime(end, start, now);
}

export function PremiumMembership({
  account,
  checkout,
  now,
  startButton,
  onStartCheckout,
  onRecoverCheckout,
  onRefreshMembership,
}: PremiumMembershipProps) {
  const observedTime = useAccountTime(account, now);
  const status = useRef<HTMLDivElement>(null);
  const focusedAction = useRef<HTMLButtonElement | null>(null);
  // A background refresh can remove or disable the focused checkout action.
  useLayoutEffect(() => {
    const button = focusedAction.current;
    if (!button || (button.isConnected && !button.disabled)) return;
    focusedAction.current = null;
    if (
      document.activeElement === document.body ||
      document.activeElement === button
    ) {
      status.current?.focus();
    }
  });
  function runAction(action: () => void) {
    // The initiating button may be disabled or removed by this action.
    status.current?.focus();
    action();
  }
  const membership =
    account.status === 'ready'
      ? membershipView(account.membership, observedTime)
      : null;
  const online = useOnline();
  const busy = checkout === 'starting';
  const canStart =
    online &&
    membership?.tier === 'Standard' &&
    !busy &&
    checkout !== 'pending' &&
    checkout !== 'unavailable' &&
    checkout !== 'storage-error';
  const paymentMessage = membership?.allowsEvents
    ? ''
    : paymentMessages[checkout];
  const paymentFailed = failedCheckouts.has(checkout) && paymentMessage;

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
            {membership.allowsEvents ? (
              <SuccessState title="Premium is active">
                Regional events are available.
              </SuccessState>
            ) : (
              <p>Regional events require active Premium.</p>
            )}
          </>
        ) : account.status === 'loading' ? (
          <LoadingState label="Checking membership…" />
        ) : (
          <p role="alert">
            We couldn’t load your membership. Use Check membership status to try
            again.
          </p>
        )}
      </div>

      <div
        className="rs-stay-actions"
        onFocusCapture={({ target }) => {
          if (target instanceof HTMLButtonElement)
            focusedAction.current = target;
        }}
        onBlurCapture={() => {
          const button = focusedAction.current;
          // A window switch can blur the button without moving focus within the page.
          if (document.activeElement === button) return;
          if (button?.isConnected && !button.disabled)
            focusedAction.current = null;
        }}
      >
        {!onStartCheckout && membership?.tier === 'Standard' && (
          <p>Checkout is currently unavailable.</p>
        )}
        {onStartCheckout && membership?.tier !== 'Premium' && (
          <button
            ref={startButton}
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
              disabled={!online}
            >
              Recover original checkout
            </button>
          )}
        <button
          className="rs-button"
          type="button"
          onClick={() => runAction(onRefreshMembership)}
          disabled={!online || account.status === 'loading' || busy}
        >
          Check membership status
        </button>
      </div>
      {!online && (
        <OfflineState>
          Reconnect to buy Premium or check your membership.
        </OfflineState>
      )}
      <p className="premium-membership__feedback" role="status">
        {paymentFailed ? '' : paymentMessage}
      </p>
      {paymentFailed && (
        <p className="premium-membership__feedback" role="alert">
          {paymentMessage}
        </p>
      )}
    </section>
  );
}
