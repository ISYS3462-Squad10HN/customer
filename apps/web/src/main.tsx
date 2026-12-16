import { StrictMode, useMemo, useSyncExternalStore } from 'react';
import { createRoot } from 'react-dom/client';
import { CustomerPortal } from './app/CustomerPortal';
import type { Session } from './app/CustomerPortal';
import {
  createAuthenticatedGet,
  portalSession,
} from './features/sign-in/session';
import { createBookingService } from './features/trips/services/bookingService';
import './app/styles.css';

const bookings = createBookingService(createAuthenticatedGet(portalSession));

function Portal() {
  const session = useSyncExternalStore(
    portalSession.subscribe,
    portalSession.getSession,
  );
  const key = portalSession.getSessionKey();
  const login = useMemo<Session>(
    () =>
      session.status === 'signed-in'
        ? { ...session, sessionKey: key ?? 'signed-in', bookings }
        : session,
    [session, key],
  );
  return <CustomerPortal session={login} />;
}

const root = document.getElementById('root');

if (!root) {
  throw new Error('Customer Portal root is missing');
}

createRoot(root).render(
  <StrictMode>
    <Portal />
  </StrictMode>,
);
