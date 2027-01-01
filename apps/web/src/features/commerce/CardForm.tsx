import { useCallback, useEffect, useRef, useState } from 'react';
import { ErrorState, LoadingState } from '../../shared/ui/StateView';
import { api, CheckoutError } from './commerceService';
import { mountCard, type Card } from './stripeCard';

export type PaymentConfig = {
  /** The test-mode publishable key; null only when the server says it has no card processor. */
  key: string | null | undefined;
  failed: boolean;
  disabled: boolean;
  retry: () => void;
};

/**
 * Only an explicit answer from the server selects the simulator. An outage leaves payment
 * unavailable, so a customer can never pay a card-mode order with a simulated choice.
 */
export function usePaymentConfig(allowSimulator = true): PaymentConfig {
  const [key, setKey] = useState<string | null>();
  const [failed, setFailed] = useState(false);
  const [disabled, setDisabled] = useState(false);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    const request = new AbortController();
    api<{ publishableKey?: unknown }>('payments/config', request.signal)
      .then(({ publishableKey }) => {
        if (publishableKey === null) {
          if (allowSimulator) setKey(null);
          else setDisabled(true);
          return;
        }
        if (
          typeof publishableKey !== 'string' ||
          !publishableKey.startsWith('pk_test_')
        )
          throw new Error('Unusable payment configuration.');
        setKey(publishableKey);
      })
      .catch((error) => {
        if (request.signal.aborted) return;
        // The optional sandbox route is absent when card checkout is disabled.
        if (
          !allowSimulator &&
          error instanceof CheckoutError &&
          error.status === 404
        )
          setDisabled(true);
        else setFailed(true);
      });
    return () => request.abort();
  }, [attempt, allowSimulator]);
  const retry = useCallback(() => {
    setFailed(false);
    setDisabled(false);
    setKey(undefined);
    setAttempt((n) => n + 1);
  }, []);
  return { key, failed, disabled, retry };
}

/** Loading and outage states shared by every page that takes a payment. */
export function PaymentOptionsStatus({ config }: { config: PaymentConfig }) {
  if (config.failed)
    return (
      <ErrorState
        title="Payment options didn’t load."
        action={
          <button type="button" className="rs-button" onClick={config.retry}>
            Retry payment options
          </button>
        }
      >
        Retry before taking any other payment action.
      </ErrorState>
    );
  if (config.disabled)
    return (
      <ErrorState
        title="Card checkout is unavailable."
        action={
          <button type="button" className="rs-button" onClick={config.retry}>
            Retry payment options
          </button>
        }
      >
        Check payment options before starting another checkout.
      </ErrorState>
    );
  if (config.key === undefined)
    return <LoadingState label="Loading payment options…" rows={2} />;
  return null;
}

export function PaymentLabel({
  label,
  paying,
}: {
  label: string;
  paying: boolean;
}) {
  return (
    <span className="rs-morph purchase-morph">
      <span aria-hidden={paying} data-label={label}>
        {!paying && label}
      </span>
      <span aria-hidden={!paying} data-label="Paying…">
        {paying && 'Paying…'}
      </span>
    </span>
  );
}

export function CardForm({
  publishableKey,
  amountMinor,
  currency,
  onCard,
}: {
  publishableKey: string;
  amountMinor: number;
  currency: string;
  onCard: (card: Card | undefined) => void;
}) {
  const field = useRef<HTMLDivElement>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'failed'>('loading');
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let current: Card | undefined;
    let active = true;
    mountCard(publishableKey, field.current!, amountMinor, currency).then(
      (card) => {
        if (!active) return card.destroy();
        current = card;
        setState('ready');
        onCard(card);
      },
      () => active && setState('failed'),
    );
    return () => {
      active = false;
      current?.destroy();
      onCard(undefined);
    };
  }, [publishableKey, amountMinor, currency, onCard, attempt]);
  return (
    <fieldset className="card-form" aria-busy={state === 'loading'}>
      <legend>Card details</legend>
      <div ref={field} hidden={state === 'failed'} />
      {state === 'loading' && (
        <LoadingState label="Loading secure card form…" rows={2} />
      )}
      {(state === 'failed' || (state === 'loading' && attempt > 0)) && (
        <p>
          {state === 'failed' && (
            <span role="alert">
              The secure card form didn’t load. Nothing has been charged.{' '}
            </span>
          )}
          <button
            type="button"
            className="rs-button"
            aria-disabled={state === 'loading'}
            onClick={() => {
              if (state !== 'failed') return;
              setState('loading');
              setAttempt((n) => n + 1);
            }}
          >
            Load card form again
          </button>
        </p>
      )}
      <p className="card-form__note">
        Test mode: use card 4242 4242 4242 4242, any future date and any CVC.
      </p>
    </fieldset>
  );
}

export const paymentPending = () =>
  new Error(
    'Your payment is still being checked. Try again shortly. You will not be charged twice.',
  );

/**
 * After the server starts a card payment, show the bank check if Stripe asks for one, then ask the
 * server to read the outcome from Stripe. The browser never reports the result itself.
 */
export async function finishCardPayment(
  challenge: (clientSecret: string) => Promise<void>,
  paymentId: string,
  signal: AbortSignal,
) {
  const { clientSecret } = await api<{ clientSecret?: unknown }>(
    'payments/' + paymentId + '/next-action',
    signal,
  );
  // After a reload no check may remain, or another tab may have finished it. Stripe still knows.
  let interrupted = false;
  if (typeof clientSecret === 'string')
    await challenge(clientSecret).catch(() => {
      interrupted = true;
    });
  const { status } = await api<{ status: string }>(
    'payments/' + paymentId + '/verify',
    signal,
    {},
  );
  // A recorded outcome outranks what the browser saw.
  if (interrupted && status !== 'FAILED' && status !== 'CAPTURED')
    throw paymentPending();
  return status;
}
