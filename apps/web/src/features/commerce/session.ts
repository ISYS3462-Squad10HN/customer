import { useMemo } from 'react';
import { useLogin } from '../../app/CustomerPortal';
export { useOnline } from '../../shared/headless/useOnline';

/**
 * The signed-in customer, from the shared Identity session. Commerce has no session of its own:
 * the gateway verifies the access token and tells Commerce who is calling.
 */
export function useCommerce() {
  const login = useLogin();
  const customerId = login?.customerId;
  const refresh = login?.membership?.refresh;
  // Stable across renders: PremiumPage lists it as an effect dependency.
  return useMemo(
    () =>
      customerId
        ? {
            customerId,
            /** Reads the membership again, e.g. once Premium has been paid for. */
            refreshSession: async () => refresh?.(),
          }
        : null,
    [customerId, refresh],
  );
}
