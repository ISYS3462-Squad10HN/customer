import { useState } from 'react';
import { createRoot } from 'react-dom/client';
import { PremiumMembership } from '../../src/features/premium/PremiumMembership';
import type { ComponentProps } from 'react';
import type { Membership } from '../../src/features/premium/membership';
import '../../src/app/styles.css';

const standard: Membership = {
  tier: 'STANDARD',
  status: 'ACTIVE',
  startedAt: null,
  validUntil: null,
};
const confirmed: Membership = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: '2026-11-20T09:00:00Z',
  validUntil: '2027-11-20T09:00:00Z',
};
const now = Date.parse('2026-12-09T10:00:00Z');
const expiry = Date.parse(confirmed.validUntil ?? '');

type Props = ComponentProps<typeof PremiumMembership>;

function CheckoutFixture() {
  const [account, setAccount] = useState<Props['account']>({ status: 'ready', membership: standard });
  const [checkout, setCheckout] = useState<Props['checkout']>('idle');
  const [atExpiry, setAtExpiry] = useState(false);
  const [confirmedByCommerce, setConfirmedByCommerce] = useState(false);

  return (
    <main className="portal">
      <p className="portal__brand">RoomScanner</p>
      <h1>Membership</h1>
      <p>Local fixture with simulated payment outcomes.</p>

      <PremiumMembership
        account={account}
        checkout={checkout}
        now={atExpiry ? expiry : now}
        onStartCheckout={() => setCheckout('pending')}
        onRefreshMembership={() => {
          setAccount({ status: 'ready', membership: confirmedByCommerce ? confirmed : standard });
          if (confirmedByCommerce) setCheckout('idle');
        }}
      />

      <fieldset>
        <legend>Fixture controls</legend>
        <button type="button" onClick={() => setCheckout('declined')}>Decline payment</button>
        <button type="button" onClick={() => setCheckout('cancelled')}>Cancel payment</button>
        <label>
          <input
            type="checkbox"
            checked={confirmedByCommerce}
            onChange={(event) => setConfirmedByCommerce(event.currentTarget.checked)}
          />
          Commerce confirms Premium
        </label>
        <label>
          <input
            type="checkbox"
            checked={atExpiry}
            onChange={(event) => setAtExpiry(event.currentTarget.checked)}
          />
          Advance to exact expiry
        </label>
      </fieldset>
    </main>
  );
}

const root = document.getElementById('root');

if (root) {
  createRoot(root).render(<CheckoutFixture />);
}
