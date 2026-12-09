import { useState } from 'react';
import type { FormEvent } from 'react';
import { createRoot } from 'react-dom/client';
import { EventAdminForm } from '../../src/features/regional-events/EventAdminForm';
import { changedEventFields, readEventForm } from '../../src/features/regional-events/eventWrite';
import type { EventWrite } from '../../src/features/regional-events/eventWrite';
import '../../src/app/styles.css';

const markets = [
  { city: 'Seoul', country: 'KR', cityCode: 'KR-SEL', timeZone: 'Asia/Seoul' },
  { city: 'Tokyo', country: 'JP', cityCode: 'JP-TYO', timeZone: 'Asia/Tokyo' },
] as const;
type SavedEvent = EventWrite & { eventId: string };
const initial: SavedEvent = {
  eventId: 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003',
  ...markets[0],
  name: 'Seoul Spring Festival',
  description: 'Spring festival with a lantern parade.',
  startDate: '2027-04-12',
  endDate: '2027-04-18',
};

function AdminFixture() {
  const [events, setEvents] = useState([initial]);
  const [selection, setSelection] = useState<string | null>(null);
  const [removing, setRemoving] = useState(false);
  const [error, setError] = useState('');
  const [status, setStatus] = useState('');
  const event = events.find((item) => item.eventId === selection);

  function select(id: string | null) {
    setSelection(id);
    setRemoving(false);
    setError('');
    setStatus('');
  }

  function save(submit: FormEvent<HTMLFormElement>) {
    submit.preventDefault();
    const result = readEventForm(new FormData(submit.currentTarget), markets);
    if ('error' in result) {
      setError(result.error);
      setStatus('');
      return;
    }
    setError('');
    if (event) {
      const changes = changedEventFields(event, result.event);
      if (Object.keys(changes).length === 0) {
        setStatus('No changes to save.');
        return;
      }
      setEvents((current) => current.map((item) => item.eventId === event.eventId ? { ...item, ...changes } : item));
      setStatus('Event updated.');
    } else {
      const created = { ...result.event, eventId: crypto.randomUUID() };
      setEvents((current) => [...current, created]);
      select(created.eventId);
      setStatus('Event created.');
    }
  }

  return (
    <main className="portal">
      <p className="portal__brand">RoomScanner</p>
      <h1>Regional events</h1>
      <p>Local administration fixture.</p>
      <label>
        Event to edit{' '}
        <select value={selection ?? ''} onChange={(change) => select(change.currentTarget.value || null)}>
          <option value="">Create a new event</option>
          {events.map((item) => <option key={item.eventId} value={item.eventId}>{item.name}</option>)}
        </select>
      </label>
      <EventAdminForm key={selection} event={event} markets={markets} error={error} onSubmit={save} />
      {event && (
        removing ? (
          <p>
            Remove {event.name}?{' '}
            <button type="button" onClick={() => {
              setEvents((current) => current.filter((item) => item.eventId !== event.eventId));
              select(null);
              setStatus('Event removed.');
            }}>Confirm removal</button>{' '}
            <button type="button" onClick={() => setRemoving(false)}>Keep event</button>
          </p>
        ) : <button type="button" onClick={() => setRemoving(true)}>Remove event</button>
      )}
      <p role="status">{status}</p>
    </main>
  );
}

const root = document.getElementById('root');
if (root) {
  createRoot(root).render(<AdminFixture />);
}
