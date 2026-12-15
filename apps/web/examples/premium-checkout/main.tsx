import { useRef, useState, useSyncExternalStore } from 'react';
import { createRoot } from 'react-dom/client';
import { PremiumMembership } from '../../src/features/premium/PremiumMembership';
import { createFixtureCheckout } from './browserCheckout';
import type { ComponentProps } from 'react';
import type { Membership } from '../../src/features/premium/membership';
import { StayPreview } from '../StayPreview';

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
  const [account, setAccount] = useState<Props['account']>({
    status: 'ready',
    membership: standard,
  });
  const loseResponse = useRef<HTMLInputElement>(null);
  const [attempt] = useState(() =>
    createFixtureCheckout('demo-customer', async () => {
      if (loseResponse.current?.checked) {
        loseResponse.current.checked = false;
        throw new Error('Simulated lost checkout response');
      }
      return 'pending';
    }),
  );
  const checkout = useSyncExternalStore(attempt.subscribe, attempt.getSnapshot);
  const [atExpiry, setAtExpiry] = useState(false);
  const [confirmedByCommerce, setConfirmedByCommerce] = useState(false);

  const attemptKey = attempt.getAttemptKey();

  return (
    <StayPreview label="Local fixture with simulated payment outcomes.">
      <header className="rs-stay-heading" data-scene="tokyo">
        <h1>Membership</h1>
      </header>

      <PremiumMembership
        account={account}
        checkout={checkout}
        now={atExpiry ? expiry : now}
        onStartCheckout={attempt.start}
        onRecoverCheckout={attempt.recover}
        onRefreshMembership={async () => {
          const membership = confirmedByCommerce ? confirmed : standard;
          setAccount({ status: 'loading' });
          await attempt.membershipChecked(membership, atExpiry ? expiry : now);
          setAccount({ status: 'ready', membership });
        }}
      />

      <fieldset className="stay-preview__controls">
        <legend>Fixture controls</legend>
        <div className="rs-stay-actions">
          <button
            className="rs-button"
            type="button"
            onClick={() =>
              attemptKey && attempt.paymentFailed(attemptKey, 'declined')
            }
            disabled={checkout !== 'pending' && checkout !== 'unavailable'}
          >
            Decline payment
          </button>
          <button
            className="rs-button"
            type="button"
            onClick={() =>
              attemptKey && attempt.paymentFailed(attemptKey, 'cancelled')
            }
            disabled={checkout !== 'pending' && checkout !== 'unavailable'}
          >
            Cancel payment
          </button>
        </div>
        <label className="rs-choice">
          <input type="checkbox" ref={loseResponse} />
          Lose the next checkout response
        </label>
        <label className="rs-choice">
          <input
            type="checkbox"
            checked={confirmedByCommerce}
            onChange={(event) =>
              setConfirmedByCommerce(event.currentTarget.checked)
            }
          />
          Commerce confirms Premium
        </label>
        <label className="rs-choice">
          <input
            type="checkbox"
            checked={atExpiry}
            onChange={(event) => setAtExpiry(event.currentTarget.checked)}
          />
          Advance to exact expiry
        </label>
      </fieldset>
    </StayPreview>
  );
}

const root = document.getElementById('root');

if (root) {
  createRoot(root).render(<CheckoutFixture />);
}
