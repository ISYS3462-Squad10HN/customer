import { authenticatedApi } from '../../shared/http';
export { isApiPath } from '../../shared/http';
import type { RefreshOutcome } from '../../shared/http';
import type { PortalSession } from '../../app/routes';
import type { SignedInSession } from './signInApi';

export type SessionStore = {
  getSession: () => PortalSession;
  /** Changes on every sign-in, so per-customer caches start empty for the next customer. */
  getSessionKey: () => string | undefined;
  getCustomerId: () => string | undefined;
  /** The JWE for an Authorization header, or undefined when signed out or expired. */
  getAccessToken: () => string | undefined;
  /** Increases on every sign-in and sign-out, so an older attempt can tell it is obsolete. */
  getGeneration: () => number;
  subscribe: (listener: () => void) => () => void;
  signIn: (session: SignedInSession) => void;
  /** Takes a refreshed token. The same customer keeps the session key and open pages. */
  renew: (session: SignedInSession) => void;
  signOut: () => void;
  /** Ends a session that Identity refused. A pending sign-in stays valid. */
  end: () => void;
  /** Shows the progress of a session check while nobody is signed in. */
  setStatus: (status: 'checking' | 'unavailable', retryAfter?: number) => void;
};

/**
 * Remembers that this browser signed in, so a guest's page load makes no session request. It holds
 * no token or identity, and removing it tells the other tabs that the customer signed out.
 */
export type SessionHint = {
  exists: () => boolean;
  remember: () => void;
  forget: () => void;
};

export const sessionHintKey = 'roomscanner:signed-in';

/** A browser that blocks storage behaves like a guest after a reload. */
function quietly<T>(work: () => T, otherwise: T) {
  try {
    return work();
  } catch {
    return otherwise;
  }
}

export const sessionHint: SessionHint = {
  exists: () =>
    quietly(() => window.localStorage.getItem(sessionHintKey) !== null, false),
  remember: () =>
    quietly(() => window.localStorage.setItem(sessionHintKey, '1'), undefined),
  forget: () =>
    quietly(() => window.localStorage.removeItem(sessionHintKey), undefined),
};

const noHint: SessionHint = {
  exists: () => false,
  remember: () => undefined,
  forget: () => undefined,
};

const signedOut: PortalSession = { status: 'signed-out' };

/**
 * Keeps the access token in memory only, never in localStorage, so a script injected into the page
 * cannot read it after a reload. sessionKeeper restores the session from the HttpOnly cookie.
 */
export function createSessionStore(
  now = () => Date.now(),
  hint = noHint,
): SessionStore {
  let current:
    | { token: string; expiresAt: number; key: string; customerId: string }
    | undefined;
  let count = 0;
  let generation = 0;
  // A returning customer is only unchecked until sessionKeeper asks Identity. Starting signed out
  // would send them to the sign-in form first.
  let session: PortalSession = hint.exists()
    ? { status: 'checking' }
    : signedOut;
  const listeners = new Set<() => void>();
  const set = (next: PortalSession) => {
    session = next;
    for (const listener of listeners) listener();
  };

  const open = (
    { accessToken, expiresInSeconds, customerId, role }: SignedInSession,
    key: string,
  ) => {
    current = {
      token: accessToken,
      expiresAt: now() + expiresInSeconds * 1000,
      key,
      customerId,
    };
    hint.remember();
    const admin = role === 'ADMIN';
    // An unchanged session keeps its identity, so a refresh does not render the portal again.
    if (session.status === 'signed-in' && session.admin === admin) return;
    // PortalRoot checks GET /memberships/me for this session before granting Premium.
    set({ status: 'signed-in', admin, premium: false });
  };
  const start = (next: SignedInSession) => {
    generation += 1;
    // A new key needs a new session object even when the role is the same.
    session = signedOut;
    open(next, `${next.customerId}:${++count}`);
  };
  const close = () => {
    current = undefined;
    hint.forget();
    set(signedOut);
  };

  return {
    getSession: () => session,
    getSessionKey: () => current?.key,
    getCustomerId: () => current?.customerId,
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
    signIn: start,
    renew(next) {
      // Another tab may have signed in as someone else: the cookie is shared.
      if (current?.customerId === next.customerId) open(next, current.key);
      else start(next);
    },
    signOut() {
      generation += 1;
      close();
    },
    end: close,
    setStatus(status, retryAfter) {
      if (!current) set({ status, ...(retryAfter ? { retryAfter } : {}) });
    },
  };
}

export const portalSession = createSessionStore(undefined, sessionHint);

/**
 * AuthenticatedGet for feature services (the Trips transport contract):
 * - only same-origin `/api/` paths receive the bearer token, so it can never reach another host;
 * - a redirect fails instead of being followed, and responses are never cached;
 * - the request ends at the caller's cancel or after `timeoutMs`, whichever comes first;
 * - an expired or refused token is refreshed once. 401 means the session is over, 503 that it could
 *   not be refreshed now, and 429 when to try again. No request leaves without a token;
 * - an answer that arrives after a sign-out or account change is discarded with an AbortError.
 */
export function createAuthenticatedGet(
  store: Pick<SessionStore, 'getAccessToken' | 'getSessionKey'>,
  refresh: () => Promise<RefreshOutcome>,
  send: typeof fetch = (input, init) => fetch(input, init),
  timeoutMs = 10_000,
) {
  const request = authenticatedApi(store, send, timeoutMs, refresh);
  return (path: string, signal: AbortSignal) => request(path, { signal });
}
