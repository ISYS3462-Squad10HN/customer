import { useEffect, useState, useSyncExternalStore } from 'react';
import type { ApiRequest } from '../../shared/http';
import { PremiumMembership } from './PremiumMembership';
import { createPremiumCheckout } from './premiumCheckout';
import type { useMembership } from './useMembership';

export async function openSandbox(
  request: ApiRequest,
  key: string,
  origin: string,
  signal: AbortSignal,
  open: (url: string) => void,
) {
  const response = await request('/api/memberships/premium/checkout', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': key },
    body: JSON.stringify({ returnPath: '/account/premium' }),
    signal,
  });
  if (response.status !== 201 && response.status !== 402) return 'unavailable';
  const data = await response.json();
  signal.throwIfAborted();
  if (response.status === 402) {
    if (data?.code !== 'PAYMENT_FAILED') return 'unavailable';
    // Render only portal-authored messages. Unknown outcomes retain the key.
    switch (data.declineCode) {
      case 'expired_card':
        return 'expired-card';
      case 'insufficient_funds':
        return 'insufficient-funds';
      case 'card_declined':
        return 'declined';
      default:
        return 'unavailable';
    }
  }
  if (
    data?.amountUsd !== 100 ||
    data.status !== 'REQUIRES_ACTION' ||
    typeof data.paymentId !== 'string' ||
    !/^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i.test(data.paymentId) ||
    typeof data.checkoutUrl !== 'string'
  )
    return 'unavailable';
  const target = new URL(data.checkoutUrl);
  if (
    target.protocol !== 'https:' ||
    target.origin !== origin ||
    target.username ||
    target.password
  )
    return 'unavailable';
  open(target.href);
  return 'pending';
}

// Use the same attempt after reload and across tabs. Without a cross-tab lock,
// show the membership only. The hosted return itself never grants access.
export function HostedMembership({
  membership,
  request,
  customerId,
  origin,
}: {
  membership: ReturnType<typeof useMembership>;
  request: ApiRequest;
  customerId: string;
  origin: string;
}) {
  const storage = 'roomscanner:premium:' + customerId;
  const [flow] = useState(() => {
    let pending: AbortController | undefined;
    let active = false;
    const checkout = createPremiumCheckout({
      readKey: () => localStorage.getItem(storage),
      saveKey: (key) =>
        key
          ? localStorage.setItem(storage, key)
          : localStorage.removeItem(storage),
      request: async (key) => {
        const controller = new AbortController();
        pending = controller;
        try {
          return await openSandbox(
            request,
            key,
            origin,
            controller.signal,
            (url) => {
              if (localStorage.getItem(storage) !== key)
                throw new Error('Checkout changed');
              window.location.assign(url);
            },
          );
        } finally {
          pending = undefined;
        }
      },
    });
    return {
      checkout,
      attach() {
        active = true;
      },
      detach() {
        active = false;
        pending?.abort();
      },
      isActive: () => active,
    };
  });
  const { checkout } = flow;
  const state = useSyncExternalStore(checkout.subscribe, checkout.getSnapshot);
  const { account, refresh } = membership;
  useEffect(() => {
    flow.attach();
    const sync = (event: StorageEvent) => {
      if (event.key === storage || event.key === null) {
        checkout.syncStoredAttempt();
        refresh();
      }
    };
    window.addEventListener('storage', sync);
    return () => {
      flow.detach();
      window.removeEventListener('storage', sync);
    };
  }, [checkout, storage, refresh, flow]);
  useEffect(() => {
    if (account.status === 'ready')
      checkout.membershipChecked(account.membership, Date.now());
  }, [account, checkout]);
  function run(action: () => void | Promise<void>) {
    void navigator.locks
      .request(storage, { ifAvailable: true }, async (lock) => {
        if (!flow.isActive()) return;
        if (!lock) {
          checkout.syncStoredAttempt();
          refresh();
          return;
        }
        await action();
      })
      .catch(() => checkout.pauseForStorageError());
  }
  return (
    <PremiumMembership
      account={account}
      checkout={state}
      onStartCheckout={() => run(checkout.start)}
      onRecoverCheckout={() => run(checkout.recover)}
      onRefreshMembership={refresh}
    />
  );
}
