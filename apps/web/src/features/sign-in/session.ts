import type { PortalSession } from '../../app/routes';
import type { SignedInSession } from './signInApi';

export type SessionStore = {
  getSession: () => PortalSession;
  /** Changes on every sign-in, so per-customer caches start empty for the next customer. */
  getSessionKey: () => string | undefined;
  /** The JWE for an Authorization header, or undefined when signed out or expired. */
  getAccessToken: () => string | undefined;
  /** Increases on every sign-in and sign-out, so an older attempt can tell it is obsolete. */
  getGeneration: () => number;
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
  let generation = 0;
  let session = signedOut;
  const listeners = new Set<() => void>();
  const set = (next: PortalSession) => {
    session = next;
    for (const listener of listeners) listener();
  };

  return {
    getSession: () => session,
    getSessionKey: () => current?.key,
    getGeneration: () => generation,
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
      generation += 1;
      current = {
        token: accessToken,
        expiresAt: now() + expiresInSeconds * 1000,
        key: `${customerId}:${++count}`,
      };
      // PortalRoot grants access only after Commerce confirms this session's membership.
      set({ status: 'signed-in', admin: role === 'ADMIN', premium: false });
    },
    signOut() {
      generation += 1;
      current = undefined;
      set(signedOut);
    },
  };
}

export const portalSession = createSessionStore();

/** True for a same-origin `/api/` path that stays under `/api/` once the URL is normalised. */
export function isApiPath(path: string) {
  if (!path.startsWith('/api/') || /[\\\s]/.test(path)) return false;
  const base = 'https://portal.invalid';
  const url = new URL(path, base);
  return url.origin === base && url.pathname.startsWith('/api/');
}

/**
 * AuthenticatedGet for feature services (the Trips transport contract):
 * - only same-origin `/api/` paths receive the bearer token, so it can never reach another host;
 * - a redirect fails instead of being followed, and responses are never cached;
 * - the request ends at the caller's cancel or after `timeoutMs`, whichever comes first;
 * - an expired token answers 401 locally, so no request leaves without one. Refresh is #82.
 */
export function createAuthenticatedGet(
  store: Pick<SessionStore, 'getAccessToken'>,
  send: typeof fetch = (input, init) => fetch(input, init),
  timeoutMs = 10_000,
) {
  return async (path: string, signal: AbortSignal): Promise<Response> => {
    if (!isApiPath(path)) throw new TypeError('Not a same-origin API path');
    const token = store.getAccessToken();
    if (!token) return new Response(null, { status: 401 });
    return send(path, {
      headers: { Accept: 'application/json', Authorization: `Bearer ${token}` },
      credentials: 'same-origin',
      cache: 'no-store',
      redirect: 'error',
      signal: AbortSignal.any([signal, AbortSignal.timeout(timeoutMs)]),
    });
  };
}
