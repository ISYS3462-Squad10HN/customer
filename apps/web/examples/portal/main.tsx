import { useState } from 'react';
import { createRoot } from 'react-dom/client';
import { CustomerPortal } from '../../src/app/CustomerPortal';
import '../../src/app/styles.css';
import { fixtureService } from '../trips/fixtures';

const bookings = fixtureService('normal');
const suggestions = [
  {
    notificationId: '0194e08c-8a21-7bd0-8c15-1e33cb4d2001',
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

function Preview() {
  const [role, setRole] = useState('Guest');
  return (
    <>
      <label>
        Local fixture only · synthetic account{' '}
        <select
          className="rs-field"
          value={role}
          onChange={(e) => setRole(e.target.value)}
        >
          <option>Guest</option>
          <option>Member</option>
          <option>Premium</option>
        </select>
      </label>
      <CustomerPortal
        session={
          role === 'Guest'
            ? { status: 'signed-out' }
            : {
                status: 'signed-in',
                sessionKey: 'preview',
                admin: false,
                premium: role === 'Premium',
                bookings,
                suggestions,
              }
        }
      />
    </>
  );
}

createRoot(document.getElementById('root')!).render(<Preview />);
