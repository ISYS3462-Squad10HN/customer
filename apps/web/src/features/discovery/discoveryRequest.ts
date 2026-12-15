export const resourceId = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
export type FailureInfo = { traceId?: string; timedOut?: boolean };

// Only display a correlation ID from the API. Never echo partner messages or proxy HTML.
export async function failureInfo(response: Response): Promise<FailureInfo> {
  try {
    const body: unknown = await response.json();
    if (
      typeof body === 'object' &&
      body !== null &&
      'traceId' in body &&
      typeof body.traceId === 'string' &&
      /^[a-zA-Z0-9_-]{8,64}$/.test(body.traceId)
    )
      return { traceId: body.traceId };
  } catch {
    /* An empty response still has a meaningful HTTP status. */
  }
  return {};
}

export function recoveryHint(failure: FailureInfo) {
  return (
    (failure.timedOut ? ' The request timed out. Please try again.' : '') +
    (failure.traceId ? ' Reference: ' + failure.traceId : '')
  );
}

// Navigation is silent. A deadline ends the loading state even if the transport ignores abort.
export function watchDiscovery<T>(
  load: (signal: AbortSignal) => Promise<T>,
  receive: (outcome: T | ({ kind: 'unavailable' } & FailureInfo)) => void,
) {
  const request = new AbortController();
  const timer = setTimeout(() => {
    request.abort();
    receive({ kind: 'unavailable', timedOut: true });
  }, 10000);
  // A discarded React effect must not consume a request or a one-shot failure.
  queueMicrotask(() => {
    if (request.signal.aborted) return;
    void load(request.signal).then((outcome) => {
      clearTimeout(timer);
      if (!request.signal.aborted) receive(outcome);
    });
  });
  return () => {
    clearTimeout(timer);
    request.abort();
  };
}
