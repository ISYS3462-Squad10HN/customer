import { authenticatedApi } from '../../shared/http';
import type { Limited, RefreshOutcome } from '../../shared/http';
import { portalSession, sessionHint, sessionHintKey } from './session';
import type { SessionHint, SessionStore } from './session';
import { createSessionApi } from './sessionApi';
import type { SessionApi } from './sessionApi';

/** Runs one session request at a time. */
export type Exclusive = <T>(work: () => Promise<T>) => Promise<T>;

/**
 * Tabs share one refresh cookie, so only one tab may replace it at a time: otherwise the slower tab
 * would send a cookie that has just been used. A browser without Web Locks runs unguarded, and
 * Identity then refuses the slower request.
 */
export const acrossTabs: Exclusive = (work) =>
  typeof navigator !== 'undefined' && navigator.locks
    ? navigator.locks.request('roomscanner:session', work)
    : work();

export type SessionKeeper = {
  /** Restores the session after a page load or a failed check. */
  restore: () => Promise<void>;
  /** Replaces the access token. Calls made together share one request. */
  refresh: () => Promise<RefreshOutcome>;
  /**
   * True only once Identity has confirmed that the session is over. False when that is unknown, and
   * Limited when the gateway refused the attempt.
   */
  signOut: () => Promise<boolean | Limited>;
  /** Follows a sign-out made in another tab. Returns the cleanup. */
  watch: () => () => void;
};

export function createSessionKeeper(
  store: SessionStore,
  api: SessionApi,
  hint: SessionHint,
  exclusive: Exclusive = acrossTabs,
): SessionKeeper {
  let pending: ReturnType<SessionKeeper['refresh']> | undefined;

  async function replace(): Promise<RefreshOutcome> {
    const generation = store.getGeneration();
    const obsolete = () => store.getGeneration() !== generation;
    try {
      return await exclusive(async (): Promise<RefreshOutcome> => {
        // A sign-in or sign-out that finished first already decided the session.
        if (obsolete()) return 'ended';
        const result = await api.refresh();
        if (obsolete()) return 'ended';
        if (result.kind === 'refreshed') store.renew(result.session);
        if (result.kind === 'ended') store.end();
        return result.kind === 'limited' ? result : result.kind;
      });
    } catch {
      return 'unavailable';
    }
  }

  const refresh: SessionKeeper['refresh'] = () => {
    pending ??= replace().finally(() => {
      pending = undefined;
    });
    return pending;
  };

  return {
    refresh,
    async restore() {
      if (pending || store.getSession().status === 'signed-in') return;
      // A guest has no session to restore, so no request is made. Another tab may also have signed
      // out while this page was loading.
      if (!hint.exists()) return store.end();
      store.setStatus('checking');
      const result = await refresh();
      if (store.getSession().status !== 'checking') return;
      if (result === 'unavailable') store.setStatus('unavailable');
      else if (typeof result === 'object')
        store.setStatus('unavailable', result.retryAfter);
    },
    async signOut() {
      // The click belongs to this session, even if the lock or a reply arrives much later.
      const key = store.getSessionKey();
      const changed = () => store.getSessionKey() !== key;
      try {
        return await exclusive(async (): Promise<boolean | Limited> => {
          // An expired or refused access token is replaced once, because only a valid one can
          // revoke the session and its refresh cookie.
          for (let attempt = 0; attempt < 2; attempt += 1) {
            // A shared refresh cookie can also switch customers during renew().
            if (!key || changed()) return false;
            const token = store.getAccessToken();
            const result = token ? await api.signOut(token) : 'refused';
            if (changed() || result === 'unavailable') return false;
            if (typeof result === 'object') return result;
            if (result === 'done') break;
            if (attempt === 1) return false;
            const renewed = await api.refresh();
            if (changed() || renewed.kind === 'unavailable') return false;
            if (renewed.kind === 'limited') return renewed;
            if (renewed.kind === 'ended') break;
            store.renew(renewed.session);
          }
          store.signOut();
          return true;
        });
      } catch {
        return false;
      }
    },
    watch() {
      const storage = (event: StorageEvent) => {
        // A null key means that all site data was cleared.
        const ours = event.key === sessionHintKey || event.key === null;
        if (ours && event.newValue === null) store.signOut();
      };
      // A page kept for the Back button receives no storage events while it is hidden.
      const shown = (event: PageTransitionEvent) => {
        if (event.persisted && !hint.exists()) store.signOut();
      };
      window.addEventListener('storage', storage);
      window.addEventListener('pageshow', shown);
      return () => {
        window.removeEventListener('storage', storage);
        window.removeEventListener('pageshow', shown);
      };
    },
  };
}

export const portalKeeper = createSessionKeeper(
  portalSession,
  createSessionApi(),
  sessionHint,
);

export const portalRequest = authenticatedApi(
  portalSession,
  undefined,
  10000,
  portalKeeper.refresh,
);
