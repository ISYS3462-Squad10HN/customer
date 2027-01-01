import type { ReactNode } from 'react';
import type { PortalPageProps } from '../../app/App';
import { PremiumPage } from '../commerce/PremiumPage';
import { usePaymentConfig } from '../commerce/CardForm';

/** Show card checkout only after the signed-in Commerce route confirms a test key. */
export function SandboxMembership({
  fallback,
  ...page
}: PortalPageProps & { fallback: ReactNode }) {
  const config = usePaymentConfig(false);
  return config.key ? <PremiumPage {...page} sandboxOnly /> : <>{fallback}</>;
}
