import { createInboxSource } from '../features/event-suggestions/inboxSource';
import { authenticatedApi } from '../shared/http';
import { useSyncExternalStore } from 'react';
import { useMembership } from '../features/premium/useMembership';
import { useMembershipTime } from '../features/premium/useMembershipTime';
import { membershipView } from '../features/premium/membership';
import {
  createAuthenticatedGet,
  portalSession,
} from '../features/sign-in/session';
import { createBookingService } from '../features/trips/services/bookingService';
import { CustomerPortal } from './CustomerPortal';
import type { Session } from './CustomerPortal';

const get = createAuthenticatedGet(portalSession);
const request = authenticatedApi(portalSession);
const suggestionSource = createInboxSource(request);
const bookings = createBookingService(get);

/** Connects the in-memory sign-in session to the portal shell. */
export function PortalRoot() {
  const session = useSyncExternalStore(
    portalSession.subscribe,
    portalSession.getSession,
  );
  const key = portalSession.getSessionKey();
  const membership = useMembership(key, get);
  const { account } = membership;
  const ready = account.status === 'ready';
  const until = ready ? account.membership.validUntil : null;
  const now = useMembershipTime(Date.parse(until ?? ''));
  const login: Session =
    session.status === 'signed-in' && key
      ? {
          ...session,
          sessionKey: key,
          customerId: portalSession.getCustomerId(),
          request,
          suggestionSource,
          bookings,
          membership,
          premium:
            ready &&
            membershipView(account.membership, now)?.allowsEvents === true,
          premiumUntil: until,
          membershipCheck: ready ? undefined : account.status,
        }
      : session.status === 'signed-in'
        ? { status: 'signed-out' }
        : session;
  return <CustomerPortal session={login} />;
}
