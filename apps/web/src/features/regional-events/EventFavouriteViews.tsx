import type { MouseEvent, ReactNode } from 'react';
import type { FavouriteWrite } from './favouriteUpdates';
import './event-favourites.css';

export type { FavouriteWrite } from './favouriteUpdates';

export type RegionalEventView = {
  eventId: string;
  name: string;
  description: string;
  city: string;
  country: string;
  cityCode: string;
  timeZone: string;
  startDate: string;
  endDate: string;
};

export type EventListEntry =
  | { eventId: string; isLocked: true }
  | (RegionalEventView & { isLocked: false; isFavorite: boolean });

export type EventRead<T> =
  | { status: 'loading' | 'unavailable' | 'locked' | 'missing' | 'signed-out' }
  | { status: 'ready'; value: T };

type Links = {
  events: string;
  favourites: string;
  event: (id: string) => string;
  follow?: (event: MouseEvent<HTMLAnchorElement>, href: string) => void;
};

export function EventListView({
  favourites,
  state,
  links,
  retry,
}: {
  favourites: boolean;
  state: EventRead<readonly EventListEntry[]>;
  links: Links;
  retry: () => void;
}) {
  return (
    <section className="portal-page event-favourites">
      <h1>{favourites ? 'Favourites' : 'Regional events'}</h1>
      <EventLink
        links={links}
        href={favourites ? links.events : links.favourites}
      >
        {favourites ? 'All events' : 'View favourites'}
      </EventLink>
      {state.status !== 'ready' ? (
        <EventReadNotice status={state.status} retry={retry} />
      ) : state.value.length === 0 ? (
        <p className="rs-status">
          {favourites ? 'No events saved yet.' : 'No regional events found.'}
        </p>
      ) : (
        <ul className="portal-account-links">
          {state.value.map((event) => (
            <li key={event.eventId}>
              {event.isLocked ? (
                <p className="rs-status">
                  Event details require active Premium.
                </p>
              ) : (
                <>
                  <EventLink links={links} href={links.event(event.eventId)}>
                    {event.name}
                  </EventLink>
                  <EventLocation event={event} />
                  {event.isFavorite ? <p>Saved to favourites</p> : null}
                </>
              )}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

export function EventDetailView({
  state,
  links,
  write,
  retry,
  onChangeFavourite,
}: {
  // GET /events/{id} omits favourite state. Only expose a write after the
  // signed-in Premium customer's saved state has also been established.
  state: EventRead<{ event: RegionalEventView; isFavorite: boolean | null }>;
  links: Links;
  write: FavouriteWrite;
  retry: () => void;
  onChangeFavourite: (eventId: string, save: boolean) => void;
}) {
  const detail =
    write === 'locked' || write === 'missing' || write === 'signed-out'
      ? ({ status: write } as const)
      : state;
  if (detail.status !== 'ready') {
    return (
      <section className="portal-page">
        <h1>Regional event</h1>
        <EventLink links={links} href={links.events}>
          All events
        </EventLink>
        <EventReadNotice status={detail.status} retry={retry} />
      </section>
    );
  }

  const { event, isFavorite } = detail.value;
  const canUpdate = typeof isFavorite === 'boolean';
  return (
    <section className="portal-page event-favourites">
      <h1>{event.name}</h1>
      <EventLink links={links} href={links.events}>
        All events
      </EventLink>
      <EventLocation event={event} />
      <p>{event.description}</p>
      {canUpdate && (
        <button
          type="button"
          className="rs-button"
          aria-disabled={write === 'pending'}
          onClick={() => {
            if (write !== 'pending')
              onChangeFavourite(event.eventId, !isFavorite);
          }}
        >
          {isFavorite ? 'Remove from favourites' : 'Save to favourites'}
        </button>
      )}
      {canUpdate && (
        <p role="status">
          {write === 'pending' ? 'Updating favourite…' : null}
          {write === 'saved' ? 'Event saved to favourites.' : null}
          {write === 'removed' ? 'Event removed from favourites.' : null}
        </p>
      )}
      {canUpdate && write === 'failed' ? (
        <p className="rs-status rs-status--error" role="alert">
          The favourite could not be updated. Try again.
        </p>
      ) : null}
    </section>
  );
}

function EventReadNotice({
  status,
  retry,
}: {
  status: Exclude<EventRead<never>['status'], 'ready'>;
  retry: () => void;
}) {
  switch (status) {
    case 'signed-out':
      return (
        <p role="alert">
          Your session has ended. <a href="/sign-in">Sign in</a> to continue.
        </p>
      );
    case 'loading':
      return <p role="status">Loading regional events…</p>;
    case 'unavailable':
      return (
        <>
          <p className="rs-status rs-status--error" role="alert">
            Regional events are temporarily unavailable.
          </p>
          <button type="button" className="rs-button" onClick={retry}>
            Retry
          </button>
        </>
      );
    case 'locked':
      return (
        <p className="rs-status">
          This page requires active Premium.{' '}
          <a href="/account/premium">View membership</a>.
        </p>
      );
    case 'missing':
      return <p className="rs-status">This event is no longer available.</p>;
  }
}

function EventLocation({ event }: { event: RegionalEventView }) {
  return (
    <>
      <p>
        {event.city}, {event.country} · {event.timeZone}
      </p>
      <p>
        <time dateTime={event.startDate}>{event.startDate}</time> to{' '}
        <time dateTime={event.endDate}>{event.endDate}</time>
      </p>
    </>
  );
}

function EventLink({
  links,
  href,
  children,
}: {
  links: Links;
  href: string;
  children: ReactNode;
}) {
  return (
    <a href={href} onClick={(event) => links.follow?.(event, href)}>
      {children}
    </a>
  );
}
