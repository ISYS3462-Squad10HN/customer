import type { PortalSession } from '../../app/routes';
import type { SignedInSession } from './signInApi';

export type SessionStore = {
  getSession: () => PortalSession;
  /** Changes on every sign-in, so per-customer caches start empty for the next customer. */
  getSessionKey: () => string | undefined;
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
  let current: { token: string; expiresAt: number; key: string } | undefined;
  let count = 0;
  let session = signedOut;
  const listeners = new Set<() => void>();
  const set = (next: PortalSession) => {
    session = next;
    for (const listener of listeners) listener();
  };

  return {
    getSession: () => session,
    getSessionKey: () => current?.key,
    getAccessToken() {
      return current && now() < current.expiresAt ? current.token : undefined;
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    signIn({ accessToken, expiresInSeconds, customerId, role }) {
      current = {
        token: accessToken,
        expiresAt: now() + expiresInSeconds * 1000,
        key: `${customerId}:${++count}`,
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

/**
 * AuthenticatedGet for feature services: adds the bearer token, and answers 401 locally once the
 * token has expired, so no request leaves without one. Refresh is #82.
 */
export function createAuthenticatedGet(
  store: Pick<SessionStore, 'getAccessToken'>,
  send: typeof fetch = (input, init) => fetch(input, init),
) {
  return (path: string, signal: AbortSignal): Promise<Response> => {
    const token = store.getAccessToken();
    if (!token) return Promise.resolve(new Response(null, { status: 401 }));
    return send(path, {
      headers: { Accept: 'application/json', Authorization: `Bearer ${token}` },
      signal,
    });
  };
}
