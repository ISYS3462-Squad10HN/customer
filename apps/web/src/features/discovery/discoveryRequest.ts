export const resourceId = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
export type FailureInfo = {
  traceId?: string;
  timedOut?: boolean;
  disconnected?: boolean;
  invalidField?: 'cursor' | 'cityCode';
  stayIssue?: 'roomQuantity' | 'checkOutDate';
  roomUnavailable?: boolean;
  retryAt?: number;
};

// Only display a correlation ID from the API. Never echo partner messages or proxy HTML.
export async function failureInfo(response: Response): Promise<FailureInfo> {
  const info: FailureInfo = {};
  if (response.status === 429) {
    const raw = response.headers.get('Retry-After')?.trim();
    if (raw) {
      const retryAt = /^\d+$/.test(raw)
        ? Date.now() + Number(raw) * 1000
        : Date.parse(raw);
      if (Number.isSafeInteger(retryAt) && retryAt > Date.now())
        info.retryAt = retryAt;
    }
  }
  try {
    const body: unknown = await response.json();
    if (
      response.status === 422 &&
      body &&
      typeof body === 'object' &&
      'code' in body &&
      body.code === 'ROOM_UNAVAILABLE'
    )
      info.roomUnavailable = true;
    if (
      response.status === 503 &&
      body &&
      typeof body === 'object' &&
      'code' in body &&
      body.code === 'SEARCH_UNAVAILABLE' &&
      'details' in body &&
      Array.isArray(body.details) &&
      body.details.length === 1 &&
      body.details[0]?.field === 'catalogue' &&
      body.details[0]?.issue === 'NOT_CONNECTED'
    )
      info.disconnected = true;
    if (
      response.status === 400 &&
      body &&
      typeof body === 'object' &&
      'code' in body &&
      body.code === 'VALIDATION_FAILED' &&
      'details' in body &&
      Array.isArray(body.details)
    ) {
      const details: unknown[] = body.details;
      const matches = (detail: unknown, field: string, issue: string) =>
        detail &&
        typeof detail === 'object' &&
        'field' in detail &&
        'issue' in detail &&
        detail.field === field &&
        detail.issue === issue;
      if (
        details.some((detail) =>
          matches(detail, 'cityCode', 'ERR_INVALID_LOCATION'),
        )
      )
        info.invalidField = 'cityCode';
      else if (
        details.length === 1 &&
        matches(details[0], 'cursor', 'ERR_INVALID_CURSOR')
      )
        info.invalidField = 'cursor';
      if (
        details.some((detail) =>
          matches(detail, 'roomQuantity', 'ROOMS_EXCEED_GUESTS'),
        )
      )
        info.stayIssue = 'roomQuantity';
      else if (
        details.some((detail) =>
          matches(detail, 'checkOutDate', 'STAY_TOO_LONG'),
        )
      )
        info.stayIssue = 'checkOutDate';
    }
    if (
      typeof body === 'object' &&
      body !== null &&
      'traceId' in body &&
      typeof body.traceId === 'string' &&
      /^[a-zA-Z0-9_-]{8,64}$/.test(body.traceId)
    )
      info.traceId = body.traceId;
  } catch {
    /* An empty response still has a meaningful HTTP status. */
  }
  return info;
}

export function recoveryHint(failure: FailureInfo) {
  return (
    (failure.timedOut ? ' The request timed out. Please try again.' : '') +
    (failure.traceId ? ' Reference: ' + failure.traceId : '')
  );
}

// Navigation is silent. Allow the five-second search gateway deadline to return its typed error.
// The browser deadline still ends loading even if the transport ignores abort.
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
