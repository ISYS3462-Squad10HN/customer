import { createPremiumCheckout } from '../../src/features/premium/premiumCheckout';

type RequestCheckout = Parameters<typeof createPremiumCheckout>[0]['request'];

// This preview simulates a single account. Store only a synthetic attempt UUID.
// Commerce must enforce the one-pending-attempt rule across devices (#90).
export function createFixtureCheckout(
  customer: string,
  request: RequestCheckout,
) {
  const slot = 'roomscanner.fixture.premium.attempt.' + customer;
  const checkout = createPremiumCheckout({
    readKey() {
      if (!navigator.locks || !customer)
        throw new Error('Cannot coordinate checkout');
      return localStorage.getItem(slot);
    },
    saveKey(key) {
      if (key) localStorage.setItem(slot, key);
      else localStorage.removeItem(slot);
    },
    request,
  });

  // localStorage alone cannot make the read, claim and release atomic.
  async function exclusive(operation: () => void | Promise<void>) {
    try {
      await navigator.locks.request(slot, () => operation());
    } catch {
      checkout.pauseForStorageError();
    }
  }

  return {
    getSnapshot: checkout.getSnapshot,
    getAttemptKey: checkout.getAttemptKey,
    subscribe(listener: () => void) {
      const unsubscribe = checkout.subscribe(listener);
      function onStorage(event: StorageEvent) {
        if (event.key === slot || event.key === null)
          checkout.syncStoredAttempt();
      }
      window.addEventListener('storage', onStorage);
      checkout.syncStoredAttempt();
      return () => {
        window.removeEventListener('storage', onStorage);
        unsubscribe();
      };
    },
    start: () => exclusive(checkout.start),
    recover: () => exclusive(checkout.recover),
    paymentFailed: (...args: Parameters<typeof checkout.paymentFailed>) =>
      exclusive(() => checkout.paymentFailed(...args)),
    membershipChecked: (
      ...args: Parameters<typeof checkout.membershipChecked>
    ) => exclusive(() => checkout.membershipChecked(...args)),
  };
}
