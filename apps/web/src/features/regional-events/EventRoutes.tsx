import { signInHref } from '../../app/routes';
import {
  useEffect,
  useId,
  useState,
  useRef,
  useSyncExternalStore,
} from 'react';
import { followPortalLink, navigate } from '../../app/navigation';
import type { ApiRequest } from '../../shared/http';
import { ApiFailure } from '../../shared/pages';
import {
  EventListView,
  EventDetailView,
  type EventRead,
  type EventDetail,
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
  requestFocus?: (target: HTMLElement) => void;
};
function withFavourite(isFavorite: EventDetail['isFavorite']) {
  return (current: EventRead<EventDetail>): EventRead<EventDetail> =>
    current.status === 'ready'
      ? { status: 'ready', value: { ...current.value, isFavorite } }
      : current;
}

function failed(e: unknown) {
  if (e instanceof ApiFailure) {
    if (e.status === 401) return 'signed-out';
    if (e.status === 403) return 'locked';
    if (e.status === 404) return 'missing';
  }
  return 'unavailable';
}

export function EventRoute({
  request,
  path,
  admin,
  premium,
  requestFocus,
}: Props) {
  const [attempt, retry] = useState(0);
  const [list, setList] = useState<EventRead<EventListEntry[]>>({
    status: 'loading',
  });
  const [detail, setDetail] = useState<EventRead<EventDetail>>({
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
          if (!signal.aborted)
            setDetail({
              status: 'ready',
              value: {
                event,
                isFavorite: premium && !manage ? 'loading' : null,
              },
            });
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
  // A saved-status retry must not reload or hide an authorized event.
  const checking =
    detail.status === 'ready' && detail.value.isFavorite === 'loading';
  useEffect(() => {
    if (!checking) return;
    const controller = new AbortController();
    const { signal } = controller;
    async function readSaved() {
      try {
        const saved = await listEvents(request, signal, true, true, id);
        if (!signal.aborted)
          setDetail(
            withFavourite(
              saved.some((item) => eventKey(item.eventId) === eventKey(id)),
            ),
          );
      } catch (error) {
        if (signal.aborted) return;
        const status = failed(error);
        if (status === 'signed-out' || status === 'locked')
          setDetail({ status });
        else setDetail(withFavourite('unavailable'));
      }
    }
    void readSaved();
    return () => controller.abort();
  }, [checking, id, request]);

  const management = useRef<HTMLElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const headingId = useId();
  useEffect(() => {
    // Do not wait for an event read, or move focus again when it completes.
    if (manage && heading.current) requestFocus?.(heading.current);
  }, [manage, requestFocus]);

  if (manage) {
    const title = listing
      ? 'Manage regional events'
      : create
        ? 'Create regional event'
        : 'Edit regional event';
    const managementRead = listing ? list : detail;
    function retryRead() {
      // Retry unmounts immediately. Keep focus outside the changing content.
      management.current?.focus();
      again();
    }
    return (
      <section
        className={`rs-stay rs-stay-content event-admin-page${listing ? '' : ' event-admin-page--editor'}`}
        ref={management}
        tabIndex={-1}
        aria-labelledby={headingId}
      >
        <h1
          id={headingId}
          ref={heading}
          tabIndex={-1}
          className="rs-stay-title"
        >
          {title}
        </h1>
        {create ? (
          <Editor request={request} />
        ) : managementRead.status !== 'ready' ? (
          <div className="event-admin-feedback">
            {managementRead.status === 'signed-out' ? (
              <p role="alert">
                Your session has ended. <a href={signInHref(path)}>Sign in</a>{' '}
                to continue.
              </p>
            ) : managementRead.status === 'missing' ? (
              <p role="alert">This event is no longer available.</p>
            ) : (
              <EventAdminList
                state={{
                  status:
                    managementRead.status === 'locked'
                      ? 'forbidden'
                      : managementRead.status,
                }}
                retry={retryRead}
                showHeading={false}
              />
            )}
            {!listing && (
              <a
                className="rs-button"
                href="/admin/events"
                onClick={(e) => followPortalLink(e, '/admin/events')}
              >
                Manage regional events
              </a>
            )}
          </div>
        ) : Array.isArray(managementRead.value) ? (
          <EventAdminList
            state={{ status: 'ready', items: managementRead.value }}
            retry={retryRead}
            showHeading={false}
          />
        ) : (
          <Editor
            request={request}
            previous={managementRead.value.event}
            reload={retryRead}
          />
        )}
      </section>
    );
  }
  if (listing)
    return (
      <EventListView
        state={list}
        links={links}
        favourites={favourites}
        retry={again}
      />
    );
  const write = writes.get(eventKey(id)) ?? 'idle';
  return (
    <EventDetailView
      state={detail}
      links={links}
      retry={again}
      write={write}
      retrySaved={() => setDetail(withFavourite('loading'))}
      onChangeFavourite={async (eventId, save) => {
        const success = await updates.change(eventId, save, (signal) =>
          requestFavourite(request, eventId, save, signal),
        );
        if (success) setDetail(withFavourite(save));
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
  const [recovery, setRecovery] = useState<
    'unknown' | 'signed-out' | 'forbidden' | 'missing'
  >();
  const [conflict, setConflict] = useState(false);
  useEffect(() => () => current.current?.abort(), []);
  async function submit(next?: EventWrite) {
    if (current.current || conflict || recovery) return;
    const controller = new AbortController();
    current.current = controller;
    setBusy(next ? 'save' : 'remove');
    setError(undefined);
    try {
      await writeEvent(request, controller.signal, previous, next);
      if (!controller.signal.aborted) navigate('/admin/events', true);
    } catch (e) {
      if (controller.signal.aborted) return;
      const status = e instanceof ApiFailure ? e.status : undefined;
      if (status === 401) setRecovery('signed-out');
      else if (status === 403) setRecovery('forbidden');
      else if (status === 404 && previous) setRecovery('missing');
      else if (status === 400 || status === 422)
        setError(
          'Check the event details and correct any invalid fields before saving again.',
        );
      else if (previous) setConflict(true);
      else setRecovery('unknown');
    } finally {
      current.current = null;
      if (!controller.signal.aborted) setBusy(undefined);
    }
  }
  return (
    <EventAdminForm
      event={previous}
      markets={markets}
      showHeading={false}
      saving={busy === 'save'}
      removing={busy === 'remove'}
      error={error}
      recovery={recovery}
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
