// The caller owns the signed-in transport. No customer ID or tier is sent
// from the page. Event Service checks eligibility for the current principal.
type Send = (
  path: string,
  options: {
    method: 'PUT' | 'DELETE';
    signal: AbortSignal;
  },
) => Promise<Response>;

export type FavouriteRefusal = 'signed-out' | 'locked' | 'missing';

export const uuid = /^[a-f\d]{8}-(?:[a-f\d]{4}-){3}[a-f\d]{12}$/i;

// The service returns canonical UUIDs even when a link used upper-case hex.
export function eventKey(eventId: string) {
  return uuid.test(eventId) ? eventId.toLowerCase() : eventId;
}

export async function requestFavourite(
  send: Send,
  eventId: string,
  save: boolean,
  signal: AbortSignal,
): Promise<void | FavouriteRefusal> {
  if (!uuid.test(eventId)) return 'missing';
  const response = await send('/api/events/' + eventId + '/favorite', {
    method: save ? 'PUT' : 'DELETE',
    signal,
  });
  if (response.status === 401) return 'signed-out';
  if (response.status === 403 && save) return 'locked';
  if (response.status === 404) return 'missing';
  if (!save && response.status === 204) return;
  if (save && response.status === 200) {
    const result: unknown = await response.json();
    if (isConfirmation(result, eventId)) return;
  }
  // A 503, malformed response or unexpected success status proves neither
  // a change to the favourite nor a change in the customer's entitlement.
  throw new Error('Unconfirmed favourite update');
}

function isConfirmation(value: unknown, eventId: string) {
  if (!value || typeof value !== 'object') return false;
  const result = value as Record<string, unknown>;
  return (
    typeof result.eventId === 'string' &&
    eventKey(result.eventId) === eventKey(eventId) &&
    typeof result.favoriteId === 'string' &&
    uuid.test(result.favoriteId) &&
    (result.notificationStatus === 'SCHEDULED' ||
      result.notificationStatus === 'REQUESTED' ||
      result.notificationStatus === 'EVENT_ENDED') &&
    (result.notifyAt === null ||
      (typeof result.notifyAt === 'string' &&
        Number.isFinite(Date.parse(result.notifyAt))))
  );
}
