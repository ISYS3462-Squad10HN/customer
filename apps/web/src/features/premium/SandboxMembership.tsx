import { useState, type ReactNode } from 'react';
import type { PortalPageProps } from '../../app/App';
import { PremiumPageWithConfig } from '../commerce/PremiumPage';
import { PaymentOptionsStatus, usePaymentConfig } from '../commerce/CardForm';
import { isId } from '../commerce/commerceService';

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
      {fallback}
      {!config.disabled && <PaymentOptionsStatus config={config} />}
      <SavedPremiumPayment
        key={customerId}
        customerId={customerId}
        navigate={page.navigate}
      />
    </>
  );
}

/** Only a previously returned payment ID can be checked while checkout is unavailable. */
function SavedPremiumPayment({
  customerId,
  navigate,
}: Pick<PortalPageProps, 'navigate'> & { customerId: string }) {
  const storage = 'roomscanner:sandbox:premium:' + customerId;
  const [saved, setSaved] = useState(() => {
    try {
      const attempt = localStorage.getItem(storage);
      const paymentId = localStorage.getItem(storage + ':payment');
      return isId(attempt) && isId(paymentId) ? { attempt, paymentId } : null;
    } catch {
      return null;
    }
  });
  if (!saved) return null;
  return (
    <section aria-label="Saved Premium payment">
      <button
        type="button"
        className="rs-button"
        onClick={() => {
          try {
            if (
              localStorage.getItem(storage) === saved.attempt &&
              localStorage.getItem(storage + ':payment') === saved.paymentId
            ) {
              navigate('/account/premium?paymentId=' + saved.paymentId, true);
              return;
            }
          } catch {
            // Browser storage is unavailable; do not guess which payment to check.
          }
          setSaved(null);
        }}
      >
        Check original payment
      </button>
    </section>
  );
}
