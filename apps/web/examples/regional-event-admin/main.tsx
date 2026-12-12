import { useState } from 'react';
import type { FormEvent } from 'react';
import { createRoot } from 'react-dom/client';
import { EventAdminForm } from '../../src/features/regional-events/EventAdminForm';
import {
  changedEventFields,
  readEventForm,
} from '../../src/features/regional-events/eventWrite';
import type {
  EventFormError,
  EventWrite,
} from '../../src/features/regional-events/eventWrite';
import '../../src/app/styles.css';

const markets = [
  { city: 'Seoul', country: 'KR', cityCode: 'KR-SEL', timeZone: 'Asia/Seoul' },
  { city: 'Tokyo', country: 'JP', cityCode: 'JP-TYO', timeZone: 'Asia/Tokyo' },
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

function AdminFixture() {
  const [events, setEvents] = useState([initial]);
  const [event, setEvent] = useState<SavedEvent>();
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
      select(created);
      setStatus('Event created.');
    }
  }

  function remove() {
    if (!event || needsReload()) {
      return;
    }
    setEvents((current) =>
      current.filter((item) => item.eventId !== event.eventId),
    );
    select();
    setStatus('Event removed.');
  }

  function reloadLatest() {
    select(latest);
    setStatus('Latest event loaded.');
  }

  return (
    <main className="portal-main">
      <p className="portal__brand">RoomScanner</p>
      <h1>Regional events</h1>
      <p>Local administration fixture.</p>
      <label>
        Event to edit{' '}
        <select
          className="rs-field"
          value={event?.eventId ?? ''}
          onChange={(change) => {
            const eventId = change.currentTarget.value;
            select(events.find((item) => item.eventId === eventId));
          }}
        >
          <option value="">Create a new event</option>
          {events.map((item) => (
            <option key={item.eventId} value={item.eventId}>
              {item.name}
            </option>
          ))}
        </select>
      </label>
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
        <button
          className="rs-button"
          type="button"
          onClick={simulateConcurrentEdit}
          disabled={conflict}
        >
          Simulate a concurrent edit
        </button>
      )}
      <p role="status">{status}</p>
    </main>
  );
}

const root = document.getElementById('root');
if (root) {
  createRoot(root).render(<AdminFixture />);
}
