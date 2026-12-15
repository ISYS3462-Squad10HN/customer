import { useState, useSyncExternalStore } from 'react';
import { createRoot } from 'react-dom/client';
import {
  browserHref,
  followPortalLink,
  subscribeToNavigation,
} from '../../src/app/navigation';
import {
  EventDetailView,
  EventListView,
} from '../../src/features/regional-events/EventFavouriteViews';
import type {
  EventListEntry,
  EventRead,
  RegionalEventView,
} from '../../src/features/regional-events/EventFavouriteViews';
import { createFavouriteUpdates } from '../../src/features/regional-events/favouriteUpdates';
import {
  eventKey,
  requestFavourite,
} from '../../src/features/regional-events/favouriteRequest';
import { StayPreview } from '../StayPreview';

const events: readonly RegionalEventView[] = [
  {
    eventId: 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003',
    name: 'Seoul Spring Festival',
    description: 'A fixture event with a lantern parade on the last evening.',
    city: 'Seoul',
    country: 'KR',
    cityCode: 'KR-SEL',
    timeZone: 'Asia/Seoul',
    startDate: '2027-04-12',
    endDate: '2027-04-18',
  },
  {
    eventId: 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0004',
    name: 'Tokyo Garden Week',
    description: 'A fixture event with evening garden walks.',
    city: 'Tokyo',
    country: 'JP',
    cityCode: 'JP-TYO',
    timeZone: 'Asia/Tokyo',
    startDate: '2027-04-20',
    endDate: '2027-04-25',
  },
];

const path = window.location.pathname;
const links = {
  events: path,
  favourites: path + '?view=favourites',
  event: (eventId: string) => path + '?event=' + encodeURIComponent(eventId),
  follow: followPortalLink,
};

function FavouriteFixture() {
  const href = useSyncExternalStore(subscribeToNavigation, browserHref);
  const url = new URL(href, window.location.origin);
  const requested = url.searchParams.get('event');
  const eventId = requested === null ? null : eventKey(requested);
  const onlyFavourites = url.searchParams.get('view') === 'favourites';
  const [favourites, setFavourites] = useState<ReadonlySet<string>>(
    () => new Set(),
  );
  const [premium, setPremium] = useState(true);
  const [admin, setAdmin] = useState(false);
  const [read, setRead] = useState<'ready' | 'loading' | 'unavailable'>(
    'ready',
  );
  const [failWrite, setFailWrite] = useState(false);
  const [expireOnSave, setExpireOnSave] = useState(false);
  const [updates] = useState(createFavouriteUpdates);
  const writes = useSyncExternalStore(updates.subscribe, updates.getSnapshot);

  function togglePremium() {
    updates.reset();
    setPremium((current) => !current);
  }

  async function changeFavourite(id: string, save: boolean) {
    if (!premium) return;
    const confirmed = await updates.change(id, save, (signal) =>
      requestFavourite(
        async () => {
          setFailWrite(false);
          if (save) setExpireOnSave(false);
          await new Promise<void>((resolve) => window.setTimeout(resolve, 160));
          if (failWrite) return new Response(null, { status: 503 });
          if (save && expireOnSave) return new Response(null, { status: 403 });
          if (!save) return new Response(null, { status: 204 });
          return Response.json({
            favoriteId: crypto.randomUUID(),
            eventId: id,
            notificationStatus: 'SCHEDULED',
            notifyAt: null,
          });
        },
        id,
        save,
        signal,
      ),
    );
    if (updates.getSnapshot().get(eventKey(id)) === 'locked') {
      updates.reset();
      setPremium(false);
      return;
    }
    if (!confirmed) return;
    setFavourites((current) => {
      const updated = new Set(current);
      if (save) updated.add(id);
      else updated.delete(id);
      return updated;
    });
  }

  const event = events.find((candidate) => candidate.eventId === eventId);
  const entries: EventListEntry[] = events
    .filter((candidate) => !onlyFavourites || favourites.has(candidate.eventId))
    .map((candidate) =>
      premium || admin
        ? {
            ...candidate,
            isLocked: false,
            isFavorite: premium && favourites.has(candidate.eventId),
          }
        : { eventId: candidate.eventId, isLocked: true },
    );
  function listState(): EventRead<EventListEntry[]> {
    if (!premium && onlyFavourites) return { status: 'locked' };
    if (read !== 'ready') return { status: read };
    return { status: 'ready', value: entries };
  }
  function detailState(): EventRead<{
    event: RegionalEventView;
    isFavorite: boolean | null;
  }> {
    if (!premium && !admin) return { status: 'locked' };
    if (read !== 'ready') return { status: read };
    if (!event) return { status: 'missing' };
    return {
      status: 'ready',
      value: {
        event,
        isFavorite: premium ? favourites.has(event.eventId) : null,
      },
    };
  }

  return (
    <StayPreview label="Local events preview">
      {eventId === null ? (
        <EventListView
          favourites={onlyFavourites}
          state={listState()}
          links={links}
          retry={() => setRead('ready')}
        />
      ) : (
        <EventDetailView
          state={detailState()}
          links={links}
          write={writes.get(eventId) ?? 'idle'}
          retry={() => setRead('ready')}
          onChangeFavourite={changeFavourite}
        />
      )}
      <fieldset className="stay-preview__controls">
        <legend>Local fixture controls</legend>
        <label className="rs-choice">
          <input type="checkbox" checked={premium} onChange={togglePremium} />
          Active Premium
        </label>
        <label className="rs-choice">
          <input
            type="checkbox"
            checked={admin}
            onChange={(e) => setAdmin(e.currentTarget.checked)}
          />
          Administrator access
        </label>
        <label className="rs-choice">
          <input
            type="checkbox"
            checked={failWrite}
            onChange={(e) => setFailWrite(e.currentTarget.checked)}
          />
          Fail the next favourite update
        </label>
        <label className="rs-choice">
          <input
            type="checkbox"
            checked={expireOnSave}
            onChange={(e) => setExpireOnSave(e.currentTarget.checked)}
          />
          Premium expires on the next save
        </label>
        <div className="rs-stay-actions">
          <button
            type="button"
            className="rs-button"
            onClick={() => setRead('loading')}
          >
            Show loading
          </button>
          <button
            type="button"
            className="rs-button"
            onClick={() => setRead('unavailable')}
          >
            Simulate an outage
          </button>
          <button
            type="button"
            className="rs-button"
            onClick={() => setRead('ready')}
          >
            Restore results
          </button>
        </div>
      </fieldset>
    </StayPreview>
  );
}

const root = document.getElementById('root');
if (root) createRoot(root).render(<FavouriteFixture />);
