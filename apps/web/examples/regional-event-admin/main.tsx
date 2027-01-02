import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import type { Dispatch, FormEvent, SetStateAction } from 'react';
import { createRoot } from 'react-dom/client';
import {
  browserHref,
  followPortalLink,
  navigate,
  subscribeToNavigation,
} from '../../src/app/navigation';
import { EventAdminList } from '../../src/features/regional-events/EventAdminList';
import type { AdminListState } from '../../src/features/regional-events/EventAdminList';
import { EventAdminForm } from '../../src/features/regional-events/EventAdminForm';
import {
  changedEventFields,
  readEventForm,
} from '../../src/features/regional-events/eventWrite';
import type {
  EventFormError,
  EventWrite,
} from '../../src/features/regional-events/eventWrite';
import { StayPreview } from '../StayPreview';

const markets = [
  { city: 'Seoul', country: 'KR', cityCode: 'KR-SEL', timeZone: 'Asia/Seoul' },
  { city: 'Tokyo', country: 'JP', cityCode: 'JP-TYO', timeZone: 'Asia/Tokyo' },
  // These four shared-market examples are local preview data, not registrations.
  {
    city: 'Hanoi',
    country: 'VN',
    cityCode: 'VN-HAN',
    timeZone: 'Asia/Ho_Chi_Minh',
  },
  {
    city: 'Bangkok',
    country: 'TH',
    cityCode: 'TH-BKK',
    timeZone: 'Asia/Bangkok',
  },
  {
    city: 'Paris',
    country: 'FR',
    cityCode: 'FR-PAR',
    timeZone: 'Europe/Paris',
  },
  {
    city: 'Berlin',
    country: 'DE',
    cityCode: 'DE-BER',
    timeZone: 'Europe/Berlin',
  },
] as const;
type SavedEvent = EventWrite & { eventId: string; revision: number };
const initial: SavedEvent = {
  eventId: 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003',
  revision: 1,
  ...markets[0],
  name: 'Seoul Spring Festival',
  description: 'Spring festival with a lantern parade.',
  startDate: '2027-04-12',
  endDate: '2027-04-18',
};

const path = window.location.pathname;
const links = {
  create: path + '?new=1',
  edit: (id: string) => path + '?edit=' + encodeURIComponent(id),
};

function AdminFixture() {
  const [events, setEvents] = useState([initial]);
  const href = useSyncExternalStore(subscribeToNavigation, browserHref);
  const query = new URL(href, window.location.origin).searchParams;
  const edit = query.get('edit');
  const selected = events.find((item) => item.eventId === edit);
  const editor = edit !== null || query.has('new');
  const title = useRef<HTMLHeadingElement>(null);
  const previousHref = useRef(href);
  useEffect(() => {
    if (previousHref.current !== href) title.current?.focus();
    previousHref.current = href;
  }, [href]);

  function list(): AdminListState {
    switch (query.get('list')) {
      case 'loading':
        return { status: 'loading' };
      case 'unavailable':
        return { status: 'unavailable' };
      case 'forbidden':
        return { status: 'forbidden' };
      default:
        return {
          status: 'ready',
          items: events.map((event) => ({ ...event, isLocked: false })),
        };
    }
  }
  return (
    <StayPreview label="Local administration fixture (sample markets only)">
      <header
        className="rs-stay-heading"
        data-scene={editor ? undefined : 'seoul'}
      >
        <h1 ref={title} tabIndex={-1}>
          {!editor
            ? 'Manage regional events'
            : edit === null
              ? 'Create event'
              : 'Edit event'}
        </h1>
        {editor && (
          <a
            className="rs-button"
            href={path}
            onClick={(e) => followPortalLink(e, path)}
          >
            All events
          </a>
        )}
      </header>
      {editor ? (
        <>
          {edit !== null && !selected ? (
            <p role="alert">This event is no longer available.</p>
          ) : (
            <Editor
              key={edit ?? 'new'}
              selected={selected}
              events={events}
              setEvents={setEvents}
            />
          )}
        </>
      ) : (
        <>
          {query.has('removed') &&
            !events.some((item) => item.eventId === query.get('removed')) && (
              <p role="status">Event removed.</p>
            )}
          <EventAdminList
            showHeading={false}
            state={list()}
            links={links}
            retry={() => navigate(path, true)}
          />
          <details className="stay-preview__controls">
            <summary>Preview list states</summary>
            <div className="rs-stay-actions">
              {['loading', 'unavailable', 'forbidden', 'ready'].map((state) => (
                <button
                  key={state}
                  className="rs-button"
                  type="button"
                  onClick={() => navigate(path + '?list=' + state)}
                >
                  {state}
                </button>
              ))}
            </div>
          </details>
        </>
      )}
    </StayPreview>
  );
}

function Editor({
  selected,
  events,
  setEvents,
}: {
  selected?: SavedEvent;
  events: SavedEvent[];
  setEvents: Dispatch<SetStateAction<SavedEvent[]>>;
}) {
  const [event, setEvent] = useState(selected);
  const [conflict, setConflict] = useState(false);
  const [error, setError] = useState<EventFormError>();
  const [status, setStatus] = useState('');
  const latest = events.find((item) => item.eventId === event?.eventId);

  function select(selected?: SavedEvent) {
    setEvent(selected);
    setConflict(false);
    setError(undefined);
    setStatus('');
  }

  function needsReload() {
    if (latest?.revision === event?.revision) {
      return false;
    }
    setConflict(true);
    setError(undefined);
    setStatus('');
    return true;
  }

  function simulateConcurrentEdit() {
    if (!latest) {
      return;
    }
    const revision = latest.revision + 1;
    const changed = {
      ...latest,
      revision,
      description: `Description saved by another administrator (revision ${revision}).`,
    };
    setEvents((current) =>
      current.map((item) =>
        item.eventId === changed.eventId ? changed : item,
      ),
    );
    setStatus('Another administrator saved a newer version in this fixture.');
  }

  function save(submit: FormEvent<HTMLFormElement>) {
    submit.preventDefault();
    if (needsReload()) {
      return;
    }
    const result = readEventForm(new FormData(submit.currentTarget), markets);
    if ('error' in result) {
      setError(result);
      setStatus('');
      return;
    }
    setError(undefined);
    if (event) {
      const changes = changedEventFields(event, result.event);
      if (Object.keys(changes).length === 0) {
        setStatus('No changes to save.');
        return;
      }
      const updated = { ...event, ...changes, revision: event.revision + 1 };
      setEvents((current) =>
        current.map((item) =>
          item.eventId === updated.eventId ? updated : item,
        ),
      );
      select(updated);
      setStatus('Event updated.');
    } else {
      const created = {
        ...result.event,
        eventId: crypto.randomUUID(),
        revision: 1,
      };
      setEvents((current) => [...current, created]);
      navigate(links.edit(created.eventId), true);
    }
  }

  function remove() {
    if (!event || needsReload()) {
      return;
    }
    setEvents((current) =>
      current.filter((item) => item.eventId !== event.eventId),
    );
    navigate(path + '?removed=' + event.eventId, true);
  }

  function reloadLatest() {
    select(latest);
    setStatus('Latest event loaded.');
  }

  return (
    <>
      <EventAdminForm
        key={event ? `${event.eventId}-${event.revision}` : 'new'}
        event={event}
        markets={markets}
        error={error}
        onSubmit={save}
        onRemove={event ? remove : undefined}
        conflict={conflict ? { reloadLatest } : undefined}
      />
      {event && (
        <div className="stay-preview__controls">
          <button
            className="rs-button"
            type="button"
            onClick={simulateConcurrentEdit}
            disabled={conflict}
          >
            Simulate a concurrent edit
          </button>
        </div>
      )}
      <p role="status">{status}</p>
    </>
  );
}

const root = document.getElementById('root');
if (root) {
  createRoot(root).render(<AdminFixture />);
}
