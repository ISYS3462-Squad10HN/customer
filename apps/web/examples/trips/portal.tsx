import { createContext, useContext, useMemo, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from '../../src/app/App';
import type { PortalPageProps, PortalPages } from '../../src/app/App';
import { navigate } from '../../src/app/navigation';
import {
  TripsListRoute,
  TripsOrderRoute,
} from '../../src/features/trips/pages/TripsRoutes';
import type { BookingService } from '../../src/features/trips/services/bookingService';
import { TripsProvider } from '../../src/features/trips/pages/TripsProvider';
import {
  DiscoveryHome,
  DiscoverySearch,
} from '../../src/features/discovery/SearchPages';
import { fixtureService } from './fixtures';
import type { Scenario } from './fixtures';
import '../../src/app/styles.css';
import './portal.css';

const fixture = createContext<{
  service: BookingService;
  sessionKey: string;
} | null>(null);
function useFixture() {
  const value = useContext(fixture);
  if (!value) throw new Error('Synthetic Trips context is missing');
  return value;
}
// Stable component types exercise the real in-place identity reset.
function List(props: PortalPageProps) {
  return <TripsListRoute {...props} {...useFixture()} />;
}
function Order(props: PortalPageProps) {
  return <TripsOrderRoute {...props} {...useFixture()} />;
}
const pages: PortalPages = {
  home: DiscoveryHome,
  search: DiscoverySearch,
  trips: List,
  order: Order,
};

function PortalFixture() {
  const [scenario, setScenario] = useState<Scenario>('normal');
  const [signedIn, setSignedIn] = useState(true);
  const [login, setLogin] = useState(1);
  const [confirmation] = useState(() => {
    let confirmed = false;
    return {
      read: () => confirmed,
      confirm: () => {
        confirmed = true;
      },
    };
  });
  const service = useMemo(
    () => fixtureService(scenario, confirmation.read),
    [scenario, confirmation],
  );
  return (
    <fixture.Provider
      value={{ service, sessionKey: `synthetic-login-${login}` }}
    >
      <aside
        className="trips-fixture-controls"
        aria-label="Synthetic fixture controls"
      >
        <p>
          <strong>Local fixture · synthetic data only.</strong> Session,
          Commerce and provider outcomes are simulated. No payment is made.
        </p>
        <div>
          <label>
            Fixture scenario{' '}
            <select
              className="rs-field"
              value={scenario}
              onChange={(event) =>
                setScenario(event.currentTarget.value as Scenario)
              }
            >
              {(
                ['normal', 'empty', 'unavailable', 'unauthorized'] as const
              ).map((value) => (
                <option key={value}>{value}</option>
              ))}
            </select>
          </label>
          <button
            type="button"
            className="rs-button"
            onClick={confirmation.confirm}
          >
            Simulate provider confirmation
          </button>
          <button
            type="button"
            className="rs-button"
            onClick={() => {
              setSignedIn((old) => !old);
              setLogin((old) => old + 1);
            }}
          >
            {signedIn ? 'Simulate sign out' : 'Simulate sign in'}
          </button>
          <button
            type="button"
            className="rs-button"
            onClick={() => setLogin((old) => old + 1)}
          >
            Replace synthetic session
          </button>
        </div>
        <p>
          Refresh the same order after confirmation: its reservation changes,
          payment remains captured. Home and Search use the merged discovery UI.
        </p>
      </aside>
      <TripsProvider
        service={service}
        sessionKey={signedIn ? `synthetic-login-${login}` : 'signed-out'}
      >
        <App
          pages={pages}
          session={
            signedIn
              ? { status: 'signed-in', admin: false, premium: false }
              : { status: 'signed-out' }
          }
        />
      </TripsProvider>
    </fixture.Provider>
  );
}

if (window.location.pathname.startsWith('/examples/')) navigate('/trips', true);
const root = document.getElementById('root');
if (root) createRoot(root).render(<PortalFixture />);
