import { StrictMode, useCallback, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from '../../src/app/App';
import { navigate } from '../../src/app/navigation';
import { ReviewEntryLink } from '../../src/features/reviews/components';
import { ReviewsProvider } from '../../src/features/reviews/runtime';
import { reviewPages } from '../../src/features/reviews/pages';
import {
  bookingId,
  eligibleBooking,
  fixtureRuntime,
  reviewId,
} from './fixtures';
import type { Scenario } from './fixtures';
import '../../src/app/styles.css';
import './styles.css';

const scenarios: Scenario[] = [
  'normal',
  'empty',
  'ineligible',
  'too-early',
  'pp-unavailable',
  'unavailable',
  'unauthorized',
  'removed',
  'lost-write',
];
const parameter = new URL(window.location.href).searchParams.get(
  'scenario',
) as Scenario;
const initial = scenarios.includes(parameter) ? parameter : 'normal';
fixtureRuntime.scenario(initial);
function TripsFixture() {
  return (
    <section className="portal-page">
      <h1>Trips review entries · fixture</h1>
      <p>
        Each entry uses synthetic, server-side eligibility evidence. No browser
        date determines eligibility.
      </p>
      <p>
        <ReviewEntryLink bookingId={eligibleBooking} eligibility="eligible" />
      </p>
      <p>
        <ReviewEntryLink
          bookingId={bookingId}
          reviewId={reviewId}
          eligibility="eligible"
        />
      </p>
    </section>
  );
}
const pages = { ...reviewPages, trips: TripsFixture };
function ReviewFixture() {
  const [scenario, setScenario] = useState(initial);
  const [signedIn, setSignedIn] = useState(true);
  const [login, setLogin] = useState(1);
  const [account, setAccount] = useState('a');
  const refuse = useCallback(() => setSignedIn(false), []);
  return (
    <ReviewsProvider
      service={fixtureRuntime.service}
      eligibility={fixtureRuntime.eligibility}
      sessionKey={`synthetic-${account}-${login}`}
      onUnauthorized={refuse}
    >
      <aside
        className="reviews-fixture"
        aria-label="Synthetic fixture controls"
      >
        <p>
          <strong>Local fixture · synthetic data only.</strong> Identity,
          eligibility, storage and mutations are simulated. No PP/PMS
          connection.
        </p>
        <div>
          <label>
            Fixture scenario{' '}
            <select
              className="rs-field"
              value={scenario}
              onChange={(event) => {
                const value = event.currentTarget.value as Scenario;
                setScenario(value);
                fixtureRuntime.scenario(value);
              }}
            >
              {scenarios.map((value) => (
                <option key={value}>{value}</option>
              ))}
            </select>
          </label>
          <button
            className="rs-button"
            type="button"
            onClick={() => {
              const value = account === 'a' ? 'b' : 'a';
              setAccount(value);
              fixtureRuntime.account(value);
              setLogin((old) => old + 1);
            }}
          >
            Switch synthetic account
          </button>
          <button
            className="rs-button"
            type="button"
            onClick={() => {
              setSignedIn((old) => !old);
              setLogin((old) => old + 1);
            }}
          >
            {signedIn ? 'Simulate sign out' : 'Simulate sign in'}
          </button>
          <button
            className="rs-button"
            type="button"
            onClick={fixtureRuntime.holdNextWrite}
          >
            Hold next write
          </button>
          <button
            className="rs-button"
            type="button"
            onClick={fixtureRuntime.releaseWrite}
          >
            Release write
          </button>
        </div>
        <p>
          Change the scenario, then refresh or retry the feature. Unsaved draft
          text stays in memory on the current page.
        </p>
      </aside>
      <App
        pages={pages}
        session={
          signedIn
            ? { status: 'signed-in', admin: false, premium: false }
            : { status: 'signed-out' }
        }
      />
    </ReviewsProvider>
  );
}
if (window.location.pathname.startsWith('/examples/'))
  navigate('/account/reviews', true);
const root = document.getElementById('root');
if (root)
  createRoot(root).render(
    <StrictMode>
      <ReviewFixture />
    </StrictMode>,
  );
