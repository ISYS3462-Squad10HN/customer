import { useMemo, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { TripsPage } from '../../src/features/trips/pages/TripsPage';
import { fixtureService } from './fixtures';
import type { Scenario } from './fixtures';
import '../../src/app/styles.css';
import './dashboard.css';

const scenarios: Scenario[] = ['normal', 'empty', 'unavailable', 'unauthorized'];
function TripsFixture() {
  const [sidebar, setSidebar] = useState(false);
  const [scenario, setScenario] = useState<Scenario>('normal');
  const confirmation = useRef(false);
  const service = useMemo(() => fixtureService(scenario, () => confirmation.current), [scenario]);
  return <div className="trips-demo">
    <a className="trips-demo__skip" href="#trips-main">Skip to trips</a>
    <header className="trips-demo__top">
      <div className="trips-demo__brand"><button type="button" className="rs-button" aria-controls="demo-sidebar" aria-expanded={sidebar} onClick={() => setSidebar(old => !old)}>Menu</button><strong>RoomScanner</strong></div>
      <nav aria-label="Primary navigation"><span aria-disabled="true">Search</span><a aria-current="page" href="#trips-main">Trips</a><span aria-disabled="true">Events</span><span aria-disabled="true">Profile</span></nav>
    </header>
    <div className="trips-demo__layout">
      <aside id="demo-sidebar" hidden={!sidebar} className="trips-demo__side">
        <p className="trips-demo__label">Your account</p>
        <nav aria-label="Account features"><a aria-current="page" href="#trips-main">Booking history</a><span>Ratings · planned</span><span>Payments · planned</span><span>Settings · planned</span></nav>
        <label htmlFor="scenario">Fixture scenario</label><select id="scenario" className="rs-field" value={scenario} onChange={e => setScenario(e.currentTarget.value as Scenario)}>{scenarios.map(item => <option key={item}>{item}</option>)}</select>
        <button className="rs-button" type="button" onClick={() => { confirmation.current = true; }}>Simulate provider confirmation</button>
        <p>Refresh bookings or order details to see the same order confirmed. Payment stays captured.</p>
      </aside>
      <main id="trips-main"><div className="trips-demo__notice">Local fixture · synthetic data only · navigation concept</div><TripsPage key={scenario} service={service} /></main>
    </div>
  </div>;
}
const root = document.getElementById('root');
if (root) createRoot(root).render(<TripsFixture />);
