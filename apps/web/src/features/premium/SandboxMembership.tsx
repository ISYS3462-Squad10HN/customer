import { useState, type ReactNode } from 'react';
import type { PortalPageProps } from '../../app/App';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { PremiumPageWithConfig } from '../commerce/PremiumPage';
import { PaymentOptionsStatus, usePaymentConfig } from '../commerce/CardForm';
import { api, isId } from '../commerce/commerceService';

/** Existing payments can be checked even when starting card checkout is unavailable. */
export function SandboxMembership({
  fallback,
  customerId,
  ...page
}: PortalPageProps & { fallback: ReactNode; customerId: string }) {
  const config = usePaymentConfig(false);
  const paymentId = new URLSearchParams(
    page.href.split('?')[1]?.split('#')[0],
  ).get('paymentId');
  if (isId(paymentId) || config.key)
    return (
      <PremiumPageWithConfig {...page} sandboxOnly paymentConfig={config} />
    );
  return (
    <>
      {config.disabled ? fallback : <PaymentOptionsStatus config={config} />}
      <SavedPremiumAttempt customerId={customerId} navigate={page.navigate} />
    </>
  );
}

/** A lookup never reserves an idempotency key or starts a checkout. */
function SavedPremiumAttempt({
  customerId,
  navigate,
}: Pick<PortalPageProps, 'navigate'> & { customerId: string }) {
  const storage = 'roomscanner:sandbox:premium:' + customerId;
  const [attempt] = useState(() => {
    try {
      const key = localStorage.getItem(storage);
      return isId(key) ? key : null;
    } catch {
      return null;
    }
  });
  const { run, busy, error } = useAsyncAction();
  if (!attempt) return null;
  return (
    <section aria-label="Saved Premium checkout">
      <button
        type="button"
        className="rs-button"
        disabled={busy}
        onClick={() =>
          void run(async (signal) => {
            if (localStorage.getItem(storage) !== attempt)
              throw new Error(
                'The saved checkout changed. Reload before checking it.',
              );
            const result = await api<{ paymentId: string }>(
              'memberships/premium/checkout-attempt',
              signal,
              undefined,
              attempt,
            );
            if (!isId(result.paymentId))
              throw new Error('The checkout could not be verified.');
            navigate('/account/premium?paymentId=' + result.paymentId, true);
          })
        }
      >
        Check original checkout
      </button>
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
