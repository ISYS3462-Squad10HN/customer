import { useRef, useState, useSyncExternalStore } from 'react';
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
  FavouriteWrite,
  RegionalEventView,
} from '../../src/features/regional-events/EventFavouriteViews';
import '../../src/app/styles.css';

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
  const eventId = url.searchParams.get('event');
  const onlyFavourites = url.searchParams.get('view') === 'favourites';
  const [favourites, setFavourites] = useState<ReadonlySet<string>>(
    () => new Set(),
  );
  const [premium, setPremium] = useState(true);
  const [read, setRead] = useState<'ready' | 'loading' | 'unavailable'>(
    'ready',
  );
  const [failWrite, setFailWrite] = useState(false);
  const [write, setWrite] = useState<{ id: string; status: FavouriteWrite }>();
  const pending = useRef(false);
  const membershipChanged = useRef(0);

  function togglePremium() {
    membershipChanged.current += 1;
    setPremium((current) => !current);
  }

  async function changeFavourite(id: string, save: boolean) {
    if (pending.current || !premium) return;
    pending.current = true;
    const membershipAtStart = membershipChanged.current;
    setWrite({ id, status: 'pending' });
    setFailWrite(false);
    await new Promise<void>((resolve) => window.setTimeout(resolve, 160));
    pending.current = false;
    if (membershipChanged.current !== membershipAtStart) {
      setWrite(undefined);
      return;
    }
    if (failWrite) {
      setWrite({ id, status: 'failed' });
      return;
    }
    setFavourites((current) => {
      const updated = new Set(current);
      if (save) updated.add(id);
      else updated.delete(id);
      return updated;
    });
    setWrite({ id, status: save ? 'saved' : 'removed' });
  }

  const event = events.find((candidate) => candidate.eventId === eventId);
  const entries: EventListEntry[] = events
    .filter((candidate) => !onlyFavourites || favourites.has(candidate.eventId))
    .map((candidate) =>
      premium
        ? {
            ...candidate,
            isLocked: false,
            isFavorite: favourites.has(candidate.eventId),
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
    isFavorite: boolean;
  }> {
    if (!premium) return { status: 'locked' };
    if (read !== 'ready') return { status: read };
    if (!event) return { status: 'missing' };
    return {
      status: 'ready',
      value: { event, isFavorite: favourites.has(event.eventId) },
    };
  }

  return (
    <main className="portal-main">
      <fieldset>
        <legend>Local fixture controls</legend>
        <label className="rs-choice">
          <input type="checkbox" checked={premium} onChange={togglePremium} />
          Active Premium
        </label>
        <label className="rs-choice">
          <input
            type="checkbox"
            checked={failWrite}
            onChange={(e) => setFailWrite(e.currentTarget.checked)}
          />
          Fail the next favourite update
        </label>
        <button
          type="button"
          className="rs-button"
          onClick={() => setRead('loading')}
        >
          Show loading
        </button>{' '}
        <button
          type="button"
          className="rs-button"
          onClick={() => setRead('unavailable')}
        >
          Simulate an outage
        </button>{' '}
        <button
          type="button"
          className="rs-button"
          onClick={() => setRead('ready')}
        >
          Restore results
        </button>
      </fieldset>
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
          write={write?.id === eventId ? write.status : 'idle'}
          retry={() => setRead('ready')}
          onChangeFavourite={changeFavourite}
        />
      )}
    </main>
  );
}

const root = document.getElementById('root');
if (root) createRoot(root).render(<FavouriteFixture />);
