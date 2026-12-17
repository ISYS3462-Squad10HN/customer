import { useState } from 'react';
import { createRoot } from 'react-dom/client';
import { CustomerPortal } from '../../src/app/CustomerPortal';
import '../../src/app/styles.css';
import { fixtureService } from '../trips/fixtures';

const bookings = fixtureService('normal');
const suggestions = [
  {
    notificationId: '0194e08c-8a21-7bd0-8c15-1e33cb4d2001',
    read: false,
    type: 'EVENT_ROOMS_SUGGESTED',
    event: {
      name: 'Seoul Spring Festival',
      city: 'Seoul',
      country: 'KR',
      cityCode: 'KR-SEL',
    },
    topProviders: [],
  },
];

// Local fixture only. A live adapter must use an authenticated, server-filtered snapshot.
const refresh = new EventTarget();
let mode = 'normal';
const source = {
  async load(signal: AbortSignal) {
    await new Promise((resolve) => setTimeout(resolve, 250));
    signal.throwIfAborted();
    if (mode === 'offline') throw new Error('Inbox unavailable');
    if (mode === 'removed') return [];
    return mode === 'replay' ? [...suggestions, ...suggestions] : suggestions;
  },
  subscribe(reload: () => void) {
    refresh.addEventListener('change', reload);
    return () => refresh.removeEventListener('change', reload);
  },
};

function Preview() {
  const [role, setRole] = useState('Guest');
  const [until, setUntil] = useState<string>();
  return (
    <>
      <label>
        Local fixture only · synthetic account{' '}
        <select
          className="rs-field"
          value={role}
          onChange={(e) => {
            const next = e.target.value;
            setRole(next);
            setUntil(
              next === 'Expires in 5 seconds'
                ? new Date(Date.now() + 5000).toISOString()
                : undefined,
            );
            mode = 'normal';
          }}
        >
          <option>Guest</option>
          <option>Member</option>
          <option>Premium</option>
          <option>Expires in 5 seconds</option>
          <option>Admin</option>
        </select>
      </label>
      {(role === 'Premium' || until) && (
        <label key={role}>
          {' '}
          Inbox fixture{' '}
          <select
            className="rs-field"
            onChange={(e) => {
              mode = e.target.value;
              refresh.dispatchEvent(new Event('change'));
            }}
          >
            <option value="normal">Connected</option>
            <option value="offline">Offline</option>
            <option value="replay">Reconnect with duplicate</option>
            <option value="removed">Favourite removed</option>
          </select>
        </label>
      )}
      <CustomerPortal
        session={
          role === 'Guest'
            ? { status: 'signed-out' }
            : {
                status: 'signed-in',
                sessionKey: role,
                admin: role === 'Admin',
                premium: role === 'Premium' || !!until,
                premiumUntil: until,
                bookings,
                suggestionSource: source,
              }
        }
      />
    </>
  );
}

createRoot(document.getElementById('root')!).render(<Preview />);
