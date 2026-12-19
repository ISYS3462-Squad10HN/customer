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

type Credentials = {
  getAccessToken: () => string | undefined;
  getSessionKey: () => string | undefined;
};
export function authenticatedApi(
  store: Credentials,
  send: typeof fetch = (url, init) => fetch(url, init),
  timeoutMs = 10000,
): ApiRequest {
  return async (path, options) => {
    const key = store.getSessionKey();
    const token = store.getAccessToken();
    if (!key || !token) return new Response(null, { status: 401 });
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
    const response = await requestApi(
      path,
      {
        ...options,
        headers: {
          ...Object.fromEntries(headers),
          Authorization: 'Bearer ' + token,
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
}
