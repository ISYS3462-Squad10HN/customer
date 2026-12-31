import { createInboxSource } from '../features/event-suggestions/inboxSource';
import { useMembership } from '../features/premium/useMembership';
import { useMembershipTime } from '../features/premium/useMembershipTime';
import { membershipView } from '../features/premium/membership';
import {
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useRef,
  useSyncExternalStore,
} from 'react';
import {
  createAuthenticatedGet,
  portalSession,
} from '../features/sign-in/session';
import {
  portalKeeper,
  portalRequest as request,
} from '../features/sign-in/sessionKeeper';
import { createBookingService } from '../features/trips/services/bookingService';
import { CheckoutRoute } from '../features/commerce/CheckoutRoute';
import { PaymentAction } from '../features/commerce/PaymentAction';
import { TripActions } from '../features/trips/components/TripDetails';
import { CustomerPortal } from './CustomerPortal';
import type { Session } from './CustomerPortal';
import type { PortalPages } from './App';
import { browserHref, navigate, subscribeToNavigation } from './navigation';

const inboxSource = createInboxSource(request);
const get = createAuthenticatedGet(portalSession, portalKeeper.refresh);
const bookings = createBookingService(get);
const restore = () => void portalKeeper.restore();

/** Connects the in-memory session to the portal shell and restores it after a page load. */
export function PortalRoot({ pages }: { pages?: PortalPages } = {}) {
  const actions = useContext(TripActions) ?? PaymentAction;
  const session = useSyncExternalStore(
    portalSession.subscribe,
    portalSession.getSession,
  );
  const key = portalSession.getSessionKey();
  const membership = useMembership(key, get);
  const { account } = membership;
  const ready = account.status === 'ready';
  const until = ready ? account.membership.validUntil : null;
  const start =
    ready &&
    account.membership.tier === 'PREMIUM' &&
    account.membership.status === 'ACTIVE'
      ? Date.parse(account.membership.startedAt ?? '')
      : 0;
  const now = useMembershipTime(Date.parse(until ?? ''), start);
  const waiting = now < start;
  const login: Session =
    session.status === 'signed-in' && key
      ? {
          ...session,
          sessionKey: key,
          customerId: portalSession.getCustomerId(),
          isCurrent: () => portalSession.getSessionKey() === key,
          request,
          inboxSource,
          bookings,
          membership: waiting
            ? { ...membership, account: { status: 'loading' } }
            : membership,
          premium:
            ready &&
            membershipView(account.membership, now)?.allowsEvents === true,
          premiumUntil: until,
          membershipCheck: waiting
            ? 'loading'
            : ready
              ? undefined
              : account.status,
        }
      : session.status === 'signed-in'
        ? { status: 'signed-out' }
        : session;
  // Before the first paint, so a returning customer never sees the signed-out page.
  useLayoutEffect(() => {
    const stop = portalKeeper.watch();
    restore();
    return stop;
  }, []);

  const left = useRef(false);
  const signOut = useCallback(async () => {
    // Home opens in the same step that ends the session. Otherwise the account page would ask the
    // customer who just signed out to sign in.
    const stop = portalSession.subscribe(() => {
      if (portalSession.getSession().status === 'signed-in') return;
      stop();
      left.current = true;
      navigate('/');
    });
    const done = await portalKeeper.signOut();
    stop();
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
    <TripActions.Provider value={actions}>
      <CustomerPortal
        pages={{ checkout: CheckoutRoute, ...pages }}
        session={login}
        retrySession={restore}
        signOut={signOut}
      />
    </TripActions.Provider>
  );
}
