import { useMemo, useSyncExternalStore } from 'react';
import {
  createAuthenticatedGet,
  portalSession,
} from '../features/sign-in/session';
import { createBookingService } from '../features/trips/services/bookingService';
import { CustomerPortal } from './CustomerPortal';
import type { Session } from './CustomerPortal';

const bookings = createBookingService(createAuthenticatedGet(portalSession));

/** Connects the in-memory sign-in session to the portal shell. */
export function PortalRoot() {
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
