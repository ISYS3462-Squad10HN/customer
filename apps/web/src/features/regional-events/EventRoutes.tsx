import { useEffect, useState, useRef, useSyncExternalStore } from 'react';
import { followPortalLink, navigate } from '../../app/navigation';
import type { ApiRequest } from '../../shared/http';
import { ApiFailure } from '../../shared/pages';
import {
  EventListView,
  EventDetailView,
  type EventRead,
  type RegionalEventView,
  type EventListEntry,
} from './EventFavouriteViews';
import { EventAdminList } from './EventAdminList';
import { EventAdminForm } from './EventAdminForm';
import {
  readEventForm,
  type EventFormError,
  type EventWrite,
} from './eventWrite';
import { listEvents, loadEvent, writeEvent } from './eventApi';
import { createFavouriteUpdates } from './favouriteUpdates';
import { requestFavourite, eventKey } from './favouriteRequest';

const links = {
  events: '/events',
  favourites: '/events/favourites',
  event: (id: string) => '/events/' + id,
  follow: followPortalLink,
};
// Only the two registered markets. Never infer a market from a draft or choose a default.
const markets = [
  { city: 'Seoul', country: 'KR', cityCode: 'KR-SEL', timeZone: 'Asia/Seoul' },
  { city: 'Tokyo', country: 'JP', cityCode: 'JP-TYO', timeZone: 'Asia/Tokyo' },
];
type Props = {
  request: ApiRequest;
  path: string;
  admin: boolean;
  premium: boolean;
};
type Detail = { event: RegionalEventView; isFavorite: boolean | null };
function failed(e: unknown) {
  if (e instanceof ApiFailure) {
    if (e.status === 401) return 'signed-out';
    if (e.status === 403) return 'locked';
    if (e.status === 404) return 'missing';
  }
  return 'unavailable';
}

export function EventRoute({ request, path, admin, premium }: Props) {
  const [attempt, retry] = useState(0);
  const [list, setList] = useState<EventRead<EventListEntry[]>>({
    status: 'loading',
  });
  const [detail, setDetail] = useState<EventRead<Detail>>({
    status: 'loading',
  });
  const [updates] = useState(createFavouriteUpdates);
  const writes = useSyncExternalStore(updates.subscribe, updates.getSnapshot);
  const manage = path.startsWith('/admin/');
  const create = path === '/admin/events/new';
  const favourites = path === links.favourites;
  const listing =
    path === links.events || favourites || path === '/admin/events';
  const id = path.split('/')[manage ? 3 : 2] ?? '';
  const again = () => {
    setList({ status: 'loading' });
    setDetail({ status: 'loading' });
    retry((v) => v + 1);
  };
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    async function read() {
      if (create) return;
      try {
        if (listing) {
          const value = await listEvents(
            request,
            signal,
            admin || premium,
            favourites,
          );
          if (!signal.aborted) setList({ status: 'ready', value });
        } else {
          const event = await loadEvent(request, id, signal);
          const saved =
            premium && !manage
              ? await listEvents(request, signal, true, true, id)
              : null;
          const isFavorite = saved
            ? saved.some((item) => eventKey(item.eventId) === eventKey(id))
            : null;
          if (!signal.aborted)
            setDetail({ status: 'ready', value: { event, isFavorite } });
        }
      } catch (error) {
        if (signal.aborted) return;
        if (listing) setList({ status: failed(error) });
        else setDetail({ status: failed(error) });
      }
    }
    void read();
    return () => {
      controller.abort();
      updates.reset();
    };
  }, [
    attempt,
    admin,
    premium,
    create,
    favourites,
    id,
    listing,
    manage,
    request,
    updates,
  ]);
  if (manage && listing)
    return (
      <EventAdminList
        state={
          list.status === 'ready'
            ? { status: 'ready', items: list.value }
            : {
                status:
                  list.status === 'loading'
                    ? 'loading'
                    : list.status === 'locked' || list.status === 'signed-out'
                      ? 'forbidden'
                      : 'unavailable',
              }
        }
        retry={again}
      />
    );
  if (listing)
    return (
      <EventListView
        state={list}
        links={links}
        favourites={favourites}
        retry={again}
      />
    );
  if (create) return <Editor request={request} />;
  if (manage && detail.status === 'ready')
    return (
      <Editor request={request} previous={detail.value.event} reload={again} />
    );
  const write = writes.get(eventKey(id)) ?? 'idle';
  return (
    <EventDetailView
      state={detail}
      links={links}
      retry={again}
      write={write}
      onChangeFavourite={async (eventId, save) => {
        const success = await updates.change(eventId, save, (signal) =>
          requestFavourite(request, eventId, save, signal),
        );
        if (success)
          setDetail((current) =>
            current.status === 'ready'
              ? {
                  status: 'ready',
                  value: { ...current.value, isFavorite: save },
                }
              : current,
          );
      }}
    />
  );
}

function Editor({
  request,
  previous,
  reload,
}: {
  request: ApiRequest;
  previous?: RegionalEventView;
  reload?: () => void;
}) {
  const current = useRef<AbortController | null>(null);
  const [busy, setBusy] = useState<'save' | 'remove'>();
  const [error, setError] = useState<string | EventFormError>();
  const [conflict, setConflict] = useState(false);
  useEffect(() => () => current.current?.abort(), []);
  async function submit(next?: EventWrite) {
    if (current.current || conflict) return;
    const controller = new AbortController();
    current.current = controller;
    setBusy(next ? 'save' : 'remove');
    setError(undefined);
    try {
      await writeEvent(request, controller.signal, previous, next);
      if (!controller.signal.aborted) navigate('/admin/events', true);
    } catch (e) {
      if (controller.signal.aborted) return;
      if (
        previous &&
        (!(e instanceof ApiFailure) || e.status >= 500 || e.status === 409)
      )
        setConflict(true);
      setError(
        e instanceof ApiFailure && e.status === 403
          ? 'Administrator access is required.'
          : 'Could not confirm the change. Check the event list before trying again.',
      );
    } finally {
      current.current = null;
      if (!controller.signal.aborted) setBusy(undefined);
    }
  }
  return (
    <EventAdminForm
      event={previous}
      markets={markets}
      saving={busy === 'save'}
      removing={busy === 'remove'}
      error={error}
      conflict={conflict && reload ? { reloadLatest: reload } : undefined}
      onRemove={previous ? () => void submit() : undefined}
      onSubmit={(e) => {
        e.preventDefault();
        const parsed = readEventForm(new FormData(e.currentTarget), markets);
        if ('event' in parsed) void submit(parsed.event);
        else setError(parsed);
      }}
    />
  );
}
