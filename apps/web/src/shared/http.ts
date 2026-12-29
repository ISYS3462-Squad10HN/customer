export type ApiOptions = Omit<RequestInit, 'method' | 'signal' | 'redirect'> & {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  signal?: AbortSignal;
};
export type ApiRequest = (
  path: string,
  options: ApiOptions,
) => Promise<Response>;

export function isApiPath(path: string) {
  if (!path.startsWith('/api/') || /[\\\s]/.test(path)) return false;
  const base = 'https://portal.invalid';
  const url = new URL(path, base);
  return url.origin === base && url.pathname.startsWith('/api/');
}

// Feature services interpret status codes and validate their own response bodies.
// Never automatically replay a write or forward a token through a redirect.
export async function requestApi(
  path: string,
  options: ApiOptions,
  send: typeof fetch = fetch,
) {
  if (!isApiPath(path)) throw new TypeError('Not a same-origin API path');
  options.signal?.throwIfAborted();
  return send(path, { ...options, redirect: 'error' });
}

/** 429: the gateway refused the request before any service saw it, so it is safe to send again. */
export type Limited = { kind: 'limited'; retryAfter?: number };

export function limited(response: Response): Limited {
  const seconds = Number(response.headers.get('Retry-After') ?? NaN);
  return {
    kind: 'limited',
    ...(Number.isSafeInteger(seconds) && seconds > 0
      ? { retryAfter: seconds }
      : {}),
  };
}

export function waitMessage(retryAfter?: number) {
  if (!retryAfter) return 'Too many attempts. Wait a minute, then try again.';
  return `Too many attempts. Try again in ${retryAfter} ${retryAfter === 1 ? 'second' : 'seconds'}.`;
}

/**
 * True when the request may have been carried out although its answer was lost: nothing came back,
 * a proxy lost the connection (502) or the gateway stopped waiting (504).
 */
export function unanswered(
  response: Response | undefined,
): response is undefined {
  return !response || response.status === 502 || response.status === 504;
}

/** What asking for a new access token came to. */
export type RefreshOutcome = 'refreshed' | 'ended' | 'unavailable' | Limited;

type Credentials = {
  getAccessToken: () => string | undefined;
  getSessionKey: () => string | undefined;
};
export function authenticatedApi(
  store: Credentials,
  send: typeof fetch = (url, init) => fetch(url, init),
  timeoutMs = 10000,
  refresh?: () => Promise<RefreshOutcome>,
): ApiRequest {
  return async (path, options) => {
    if (!isApiPath(path)) throw new TypeError('Not a same-origin API path');
    const key = store.getSessionKey();
    const token = store.getAccessToken();
    if (!key) return new Response(null, { status: 401 });
    const headers = new Headers(options.headers);

    if (!headers.has('Accept')) headers.set('Accept', 'application/json');
    const accept = headers.get('Accept')!;
    const streaming = accept === 'text/event-stream';
    headers.delete('Accept');
    headers.delete('Authorization');
    const signal = streaming
      ? options.signal
      : AbortSignal.any([
          ...(options.signal ? [options.signal] : []),
          AbortSignal.timeout(timeoutMs),
        ]);
    const request = async (bearer: string) => {
      const response = await requestApi(
        path,
        {
          ...options,
          headers: {
            ...Object.fromEntries(headers),
            Authorization: 'Bearer ' + bearer,
            Accept: accept,
          },
          signal,
          credentials: 'same-origin',
          cache: 'no-store',
        },
        send,
      );
      if (store.getSessionKey() !== key || signal?.aborted)
        throw new DOMException('Request superseded', 'AbortError');
      return response;
    };
    const result = token
      ? await request(token)
      : new Response(null, { status: 401 });
    // Only reads can be retried. A refused payment or event write must never
    // be repeated automatically, even when the session can be refreshed.
    if (
      result.status !== 401 ||
      !refresh ||
      (options.method ?? 'GET') !== 'GET'
    )
      return result;
    if (store.getSessionKey() === key && store.getAccessToken() === token) {
      const outcome = await unlessAborted(
        refresh(),
        signal ?? AbortSignal.timeout(timeoutMs),
      );
      if (outcome === 'ended') return new Response(null, { status: 401 });
      if (outcome === 'unavailable') return new Response(null, { status: 503 });
      if (outcome !== 'refreshed')
        return new Response(null, {
          status: 429,
          headers: outcome.retryAfter
            ? { 'Retry-After': String(outcome.retryAfter) }
            : {},
        });
    }
    const next = store.getAccessToken();
    if (store.getSessionKey() !== key || !next)
      throw new DOMException('The session changed', 'AbortError');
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
