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
  /** Takes a refreshed token. The same customer keeps the session key and open pages. */
  renew: (session: SignedInSession) => void;
  signOut: () => void;
  /** Ends a session that Identity refused. A pending sign-in stays valid. */
  end: () => void;
  /** Shows the progress of a session check while nobody is signed in. */
  setStatus: (status: 'checking' | 'unavailable') => void;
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
  let session = signedOut;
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
    setStatus(status) {
      if (!current) set({ status });
    },
  };
}

export const portalSession = createSessionStore(undefined, sessionHint);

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
 * - an expired or refused token is refreshed once. 401 means the session is over, and 503 that it
 *   could not be refreshed now. No request leaves without a token;
 * - an answer that arrives after a sign-out or account change is discarded with an AbortError.
 */
export function createAuthenticatedGet(
  store: Pick<SessionStore, 'getAccessToken' | 'getSessionKey'>,
  refresh: () => Promise<'refreshed' | 'ended' | 'unavailable'>,
  send: typeof fetch = (input, init) => fetch(input, init),
  timeoutMs = 10_000,
) {
  return async (path: string, signal: AbortSignal): Promise<Response> => {
    if (!isApiPath(path)) throw new TypeError('Not a same-origin API path');
    const key = store.getSessionKey();
    if (!key) return new Response(null, { status: 401 });
    const limit = AbortSignal.any([signal, AbortSignal.timeout(timeoutMs)]);
    const request = async (token: string) => {
      const response = await send(path, {
        headers: {
          Accept: 'application/json',
          Authorization: `Bearer ${token}`,
        },
        credentials: 'same-origin',
        cache: 'no-store',
        redirect: 'error',
        signal: limit,
      });
      // The customer may have signed out or changed while this answer was on its way.
      if (store.getSessionKey() !== key) {
        throw new DOMException('The session changed', 'AbortError');
      }
      return response;
    };

    const token = store.getAccessToken();
    if (token) {
      const response = await request(token);
      if (response.status !== 401) return response;
    }
    // Another request may have replaced the refused token already.
    if (store.getSessionKey() === key && store.getAccessToken() === token) {
      const result = await unlessAborted(refresh(), limit);
      if (result !== 'refreshed') {
        return new Response(null, { status: result === 'ended' ? 401 : 503 });
      }
    }
    const next = store.getAccessToken();
    if (store.getSessionKey() !== key || !next) {
      throw new DOMException('The session changed', 'AbortError');
    }
    return request(next);
  };
}

/** Stops waiting on abort. The refresh itself continues, because it replaces the shared cookie. */
function unlessAborted<T>(work: Promise<T>, signal: AbortSignal): Promise<T> {
  return new Promise((resolve, reject) => {
    const abort = () => reject(signal.reason);
    if (signal.aborted) abort();
    signal.addEventListener('abort', abort, { once: true });
    work
      .then(resolve, reject)
      .finally(() => signal.removeEventListener('abort', abort));
  });
}
