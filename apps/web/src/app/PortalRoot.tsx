import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useSyncExternalStore,
} from 'react';
import {
  createAuthenticatedGet,
  portalSession,
} from '../features/sign-in/session';
import { portalKeeper } from '../features/sign-in/sessionKeeper';
import { createBookingService } from '../features/trips/services/bookingService';
import { CustomerPortal } from './CustomerPortal';
import type { Session } from './CustomerPortal';
import { browserHref, navigate, subscribeToNavigation } from './navigation';

const bookings = createBookingService(
  createAuthenticatedGet(portalSession, portalKeeper.refresh),
);
const restore = () => void portalKeeper.restore();

/** Connects the in-memory session to the portal shell and restores it after a page load. */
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
  // Before the first paint, so a returning customer never sees the signed-out page.
  useLayoutEffect(() => {
    const stop = portalKeeper.watch();
    restore();
    return stop;
  }, []);

  const left = useRef(false);
  const signOut = useCallback(async () => {
    const done = await portalKeeper.signOut();
    if (done) {
      left.current = true;
      navigate('/');
    }
    return done;
  }, []);
  const href = useSyncExternalStore(subscribeToNavigation, browserHref);
  useEffect(() => {
    // The sign-out button is gone, so move focus to the page that replaced it.
    if (!left.current || session.status === 'signed-in') return;
    left.current = false;
    document.getElementById('portal-content')?.focus();
  }, [session, href]);

  return (
    <CustomerPortal session={login} retrySession={restore} signOut={signOut} />
  );
}
