import type { PortalSession } from '../../app/routes';
import type { SignedInSession } from './signInApi';

export type SessionStore = {
  getSession: () => PortalSession;
  /** The JWE for an Authorization header, or undefined when signed out or expired. */
  getAccessToken: () => string | undefined;
  subscribe: (listener: () => void) => () => void;
  signIn: (session: SignedInSession) => void;
  signOut: () => void;
};

const signedOut: PortalSession = { status: 'signed-out' };

/**
 * Keeps the access token in memory only, never in localStorage, so a script injected into the page
 * cannot read it after a reload. Refresh (#82) restores the session from the HttpOnly cookie.
 */
export function createSessionStore(now = () => Date.now()): SessionStore {
  let current: { token: string; expiresAt: number } | undefined;
  let session = signedOut;
  const listeners = new Set<() => void>();
  const set = (next: PortalSession) => {
    session = next;
    for (const listener of listeners) listener();
  };

  return {
    getSession: () => session,
    getAccessToken() {
      return current && now() < current.expiresAt ? current.token : undefined;
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    signIn({ accessToken, expiresInSeconds, role }) {
      current = {
        token: accessToken,
        expiresAt: now() + expiresInSeconds * 1000,
      };
      // Premium comes from GET /memberships/me, which this change does not call yet.
      set({ status: 'signed-in', admin: role === 'ADMIN', premium: false });
    },
    signOut() {
      current = undefined;
      set(signedOut);
    },
  };
}

export const portalSession = createSessionStore();
