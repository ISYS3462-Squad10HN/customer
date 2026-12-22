import { membershipView } from './membership';
import type { Membership } from './membership';

type Decline = 'declined' | 'expired-card' | 'insufficient-funds';
type PaymentOutcome = 'pending' | Decline | 'cancelled' | 'unavailable';
export type CheckoutState =
  'idle' | 'starting' | 'storage-error' | PaymentOutcome;

// Each customer has an isolated store shared by their tabs.
// Only a definitive Commerce result may release the original attempt.
type CheckoutOptions = {
  readKey: () => string | null;
  saveKey: (key: string | null) => void;
  request: (key: string, signal?: AbortSignal) => Promise<PaymentOutcome>;
};

export function createPremiumCheckout({
  readKey,
  saveKey,
  request,
}: CheckoutOptions) {
  let key: string | null = null;
  let state: CheckoutState = 'idle';
  try {
    key = readKey();
    if (key) state = 'unavailable';
  } catch {
    // A failed read cannot establish whether there is an existing checkout.
    state = 'storage-error';
  }
  const listeners = new Set<() => void>();

  function update(next: CheckoutState) {
    state = next;
    for (const listener of listeners) listener();
  }

  // A restored page can outlive the attempt it originally read. Never replace,
  // replay or clear a different attempt in the same login's storage.
  function matchesStoredAttempt() {
    try {
      const stored = readKey();
      if (stored === key) return true;
      key = stored;
    } catch {
      key = null;
    }
    update(key ? 'unavailable' : 'storage-error');
    return false;
  }

  function finish(next: Decline | 'cancelled' | 'idle') {
    if (!matchesStoredAttempt()) return;
    key = null;
    try {
      saveKey(null);
    } catch {
      update('storage-error');
      return;
    }
    update(next);
  }

  async function submit(attempt: string, ...args: [signal?: AbortSignal]) {
    update('starting');
    let outcome: PaymentOutcome;
    try {
      outcome = await request(attempt, ...args);
    } catch {
      outcome = 'unavailable';
    }
    if (key !== attempt) return;
    if (
      outcome === 'declined' ||
      outcome === 'cancelled' ||
      outcome === 'expired-card' ||
      outcome === 'insufficient-funds'
    ) {
      finish(outcome);
    } else if (matchesStoredAttempt()) {
      update(outcome);
    }
  }

  return {
    getSnapshot: () => state,
    getAttemptKey: () => key,
    syncStoredAttempt: matchesStoredAttempt,
    pauseForStorageError: () => update('storage-error'),
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    start(...args: [signal?: AbortSignal]) {
      if (key || state === 'storage-error' || !matchesStoredAttempt()) return;
      try {
        const attempt = crypto.randomUUID();
        saveKey(attempt);
        key = attempt;
      } catch {
        update('storage-error');
        return;
      }
      if (!matchesStoredAttempt()) return;
      return submit(key, ...args);
    },
    recover(...args: [signal?: AbortSignal]) {
      if (!key || state !== 'unavailable' || !matchesStoredAttempt()) return;
      return submit(key, ...args);
    },
    paymentFailed(attempt: string, result: 'declined' | 'cancelled') {
      if (key === attempt) finish(result);
    },
    membershipChecked(membership: Membership, now: number) {
      if (key && membershipView(membership, now)?.allowsEvents) finish('idle');
    },
  };
}
