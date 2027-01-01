import type { ReactNode } from 'react';
import type { PortalPageProps } from '../../app/App';
import { PremiumPage } from '../commerce/PremiumPage';
import { PaymentOptionsStatus, usePaymentConfig } from '../commerce/CardForm';
import { isId } from '../commerce/commerceService';

/** Show card checkout only after the signed-in Commerce route confirms a test key. */
export function SandboxMembership({
  fallback,
  ...page
}: PortalPageProps & { fallback: ReactNode }) {
  const config = usePaymentConfig(false, true);
  const order = new URL(
    page.href,
    'https://roomscanner.invalid',
  ).searchParams.get('paymentId');
  // A known payment remains readable even when the processor is unavailable or off.
  if (isId(order) || (config.key && !config.failed))
    return <PremiumPage {...page} sandboxOnly paymentConfig={config} />;
  return (
    <>
      {fallback}
      <PaymentOptionsStatus config={config} />
    </>
  );
}
