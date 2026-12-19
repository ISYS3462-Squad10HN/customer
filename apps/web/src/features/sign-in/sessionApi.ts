import { requestApi, type ApiOptions } from '../../shared/http';
import { readJson, readSession } from './signInApi';
import type { SignedInSession } from './signInApi';

export type RefreshResult =
  | { kind: 'refreshed'; session: SignedInSession }
  /** Identity refused the refresh cookie: the customer has to sign in again. */
  | { kind: 'ended' }
  /** No usable answer, so the session may still exist. */
  | { kind: 'unavailable' };

export type SessionApi = {
  refresh: () => Promise<RefreshResult>;
  signOut: (accessToken: string) => Promise<'done' | 'refused' | 'unavailable'>;
};

/** refreshSession and revokeCurrentSession (CP-LOGIN-M03, M04, U02). */
export function createSessionApi(
  send: typeof fetch = (input, init) => fetch(input, init),
  timeoutMs = 15_000,
): SessionApi {
  const call = async (path: string, init: ApiOptions) => {
    try {
      return await requestApi(
        path,
        {
          ...init,
          credentials: 'same-origin',
          cache: 'no-store',

          // Each refresh replaces the cookie. Closing the page must not lose the replacement.
          keepalive: true,
          signal: AbortSignal.timeout(timeoutMs),
        },
        send,
      );
    } catch {
      return undefined;
    }
  };

  return {
    async refresh() {
      const response = await call('/api/auth/tokens/refresh', {
        method: 'POST',
      });
      if (response?.status === 401) return { kind: 'ended' };
      const session =
        response?.status === 200
          ? readSession(await readJson(response))
          : undefined;
      return session ? { kind: 'refreshed', session } : { kind: 'unavailable' };
    },
    async signOut(accessToken) {
      const response = await call('/api/auth/sessions/current', {
        method: 'DELETE',
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      if (response?.status === 204) return 'done';
      return response?.status === 401 ? 'refused' : 'unavailable';
    },
  };
}
