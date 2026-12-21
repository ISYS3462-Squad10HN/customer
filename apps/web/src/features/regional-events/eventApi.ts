import type { ApiRequest } from '../../shared/http';
import { ApiFailure, readPages } from '../../shared/pages';
import type { EventListEntry, RegionalEventView } from './EventFavouriteViews';
import { validDate, changedEventFields, type EventWrite } from './eventWrite';
import { eventKey, uuid } from './favouriteRequest';

function event(value: unknown, id?: string): RegionalEventView {
  const e = value as RegionalEventView;
  if (
    !e ||
    typeof e.eventId !== 'string' ||
    !uuid.test(e.eventId) ||
    (id && eventKey(e.eventId) !== eventKey(id)) ||
    typeof e.name !== 'string' ||
    !e.name.trim() ||
    [...e.name].length > 200 ||
    typeof e.description !== 'string' ||
    [...e.description].length > 4000 ||
    typeof e.city !== 'string' ||
    [...e.city].length > 100 ||
    !e.city.trim() ||
    typeof e.country !== 'string' ||
    typeof e.cityCode !== 'string' ||
    !/^[A-Z]{2}-[A-Z]{3}$/.test(e.cityCode) ||
    !e.cityCode.startsWith(e.country + '-') ||
    typeof e.timeZone !== 'string' ||
    !e.timeZone ||
    typeof e.startDate !== 'string' ||
    typeof e.endDate !== 'string' ||
    !validDate(e.startDate) ||
    !validDate(e.endDate) ||
    e.endDate < e.startDate
  )
    throw new ApiFailure(502);
  return e;
}
export async function listEvents(
  request: ApiRequest,
  signal: AbortSignal,
  full: boolean,
  favourites = false,
  findId?: string,
) {
  const items = new Map<string, EventListEntry>();
  const path = favourites ? '/api/events/favorites' : '/api/events';
  function decode(value: unknown): EventListEntry {
    const entry = value as EventListEntry;
    if (
      !entry ||
      typeof entry.eventId !== 'string' ||
      !uuid.test(entry.eventId)
    )
      throw new ApiFailure(502);
    if (!full || entry.isLocked === true) {
      if (favourites) throw new ApiFailure(403);
      return { eventId: entry.eventId, isLocked: true };
    }
    if (
      entry.isLocked !== false ||
      typeof entry.isFavorite !== 'boolean' ||
      (favourites && !entry.isFavorite)
    )
      throw new ApiFailure(502);
    return { ...event(entry), isLocked: false, isFavorite: entry.isFavorite };
  }
  for await (const page of readPages(request, path, signal, decode)) {
    for (const item of page) items.set(eventKey(item.eventId), item);
    if (findId && items.has(eventKey(findId))) break;
  }
  return [...items.values()];
}

export async function loadEvent(
  request: ApiRequest,
  id: string,
  signal: AbortSignal,
) {
  if (!uuid.test(id)) throw new ApiFailure(404);
  const response = await request('/api/events/' + id, { signal });
  if (response.status !== 200) throw new ApiFailure(response.status);
  return event(await response.json(), id);
}

export async function writeEvent(
  request: ApiRequest,
  signal: AbortSignal,
  previous?: RegionalEventView,
  next?: EventWrite,
) {
  if (!previous && !next) throw new Error('No event selected');
  const method = !next ? 'DELETE' : previous ? 'PATCH' : 'POST';
  const body = previous && next ? changedEventFields(previous, next) : next;
  if (body && !Object.keys(body).length) return;
  const response = await request(
    '/api/events' + (previous ? '/' + previous.eventId : ''),
    {
      signal,
      method,
      ...(body
        ? {
            headers: {
              'Content-Type': previous
                ? 'application/merge-patch+json'
                : 'application/json',
            },
            body: JSON.stringify(body),
          }
        : {}),
    },
  );
  if (response.status !== { POST: 201, PATCH: 200, DELETE: 204 }[method])
    throw new ApiFailure(response.status);
  if (next) event(await response.json(), previous?.eventId);
}
