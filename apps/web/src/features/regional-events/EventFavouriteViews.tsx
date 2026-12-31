import { useRef } from 'react';
import type { MouseEvent, ReactNode } from 'react';
import type { FavouriteWrite } from './favouriteUpdates';
import './event-favourites.css';
import { flyTo } from '../../shared/headless/motion';
import { useOnline } from '../../shared/headless/useOnline';
import {
  EmptyState,
  ErrorState,
  LoadingState,
  OfflineState,
} from '../../shared/ui/StateView';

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

export type EventDetail = {
  event: RegionalEventView;
  isFavorite: boolean | null | 'loading' | 'unavailable';
};

export type EventRead<T> =
  | { status: 'loading' | 'unavailable' | 'locked' | 'missing' | 'signed-out' }
  | { status: 'ready'; value: T };

type Links = {
  events: string;
  favourites: string;
  event: (id: string) => string;
  follow?: (event: MouseEvent<HTMLAnchorElement>, href: string) => void;
};

function useEventRetry(retry: () => void) {
  const heading = useRef<HTMLHeadingElement>(null);
  function retryRead() {
    // The retry button disappears when the request starts.
    heading.current?.focus();
    retry();
  }
  return { heading, retryRead };
}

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
  const { heading, retryRead } = useEventRetry(retry);
  const visible =
    state.status === 'ready'
      ? state.value.filter((event) => !event.isLocked)
      : [];
  const locked =
    state.status === 'ready' ? state.value.length - visible.length : 0;
  return (
    <section className="rs-stay rs-stay-content event-favourites">
      <header className="rs-stay-heading" data-scene="seoul">
        <h1 ref={heading} tabIndex={-1}>
          {favourites ? 'Favourites' : 'Regional events'}
        </h1>
        {(favourites || !locked || visible.length > 0) && (
          <EventLink
            className="rs-button"
            links={links}
            href={favourites ? links.events : links.favourites}
          >
            {favourites ? 'All events' : 'View favourites'}
          </EventLink>
        )}
      </header>
      {locked > 0 && (
        <div className="rs-stay-panel">
          <p>
            {locked} {locked === 1 ? 'event' : 'events'} locked. Event details
            require active Premium.
          </p>
          <EventLink
            className="rs-button rs-button--primary"
            links={links}
            href="/account/premium"
          >
            View membership
          </EventLink>
        </div>
      )}
      {state.status !== 'ready' ? (
        <EventReadNotice status={state.status} retry={retryRead} />
      ) : state.value.length === 0 ? (
        favourites ? (
          <EmptyState
            title="No events saved yet"
            action={
              <EventLink
                className="rs-button rs-button--primary"
                links={links}
                href={links.events}
              >
                Browse events
              </EventLink>
            }
          >
            Save an event and it stays here for your next trip.
          </EmptyState>
        ) : (
          <EmptyState
            title="No regional events found"
            action={
              <a className="rs-button rs-button--primary" href="/search">
                Search stays
              </a>
            }
          >
            New events appear here as partners publish them.
          </EmptyState>
        )
      ) : (
        visible.length > 0 && (
          <ul className="event-favourites__list">
            {visible.map((event) => (
              <li key={event.eventId} className="rs-stay-panel">
                <EventLink
                  className="rs-stay-title"
                  links={links}
                  href={links.event(event.eventId)}
                >
                  {event.name}
                </EventLink>
                <EventLocation event={event} />
                {event.isFavorite ? (
                  <p className="event-favourites__saved">Saved to favourites</p>
                ) : null}
              </li>
            ))}
          </ul>
        )
      )}
    </section>
  );
}

export function EventDetailView({
  state,
  links,
  write,
  retry,
  retrySaved,
  onChangeFavourite,
}: {
  // GET /events/{id} omits favourite state. Only expose a write after the
  // signed-in Premium customer's saved state has also been established.
  state: EventRead<EventDetail>;
  links: Links;
  write: FavouriteWrite;
  retry: () => void;
  retrySaved?: () => void;
  onChangeFavourite: (eventId: string, save: boolean) => void;
}) {
  const { heading, retryRead } = useEventRetry(retry);
  const online = useOnline();
  const detail =
    write === 'locked' || write === 'missing' || write === 'signed-out'
      ? ({ status: write } as const)
      : state;
  if (detail.status !== 'ready') {
    return (
      <section className="rs-stay rs-stay-content event-favourites">
        <header className="rs-stay-heading">
          <h1 ref={heading} tabIndex={-1}>
            Regional event
          </h1>
          <EventLink className="rs-button" links={links} href={links.events}>
            All events
          </EventLink>
        </header>
        <EventReadNotice status={detail.status} retry={retryRead} />
      </section>
    );
  }

  const { event, isFavorite } = detail.value;
  const canUpdate = typeof isFavorite === 'boolean';
  return (
    <section className="rs-stay rs-stay-content event-favourites">
      <header
        className="rs-stay-heading"
        data-scene={
          event.cityCode === 'KR-SEL'
            ? 'seoul'
            : event.cityCode === 'JP-TYO'
              ? 'tokyo'
              : undefined
        }
      >
        <h1 ref={heading} tabIndex={-1}>
          {event.name}
        </h1>
        <EventLink className="rs-button" links={links} href={links.events}>
          All events
        </EventLink>
      </header>
      <div className="rs-stay-panel event-favourites__details">
        <EventLocation event={event} />
        <p>{event.description}</p>
      </div>
      {(isFavorite === 'loading' || isFavorite === 'unavailable') && (
        <div className="rs-stay-actions">
          <button type="button" className="rs-button" disabled>
            Favourite
          </button>
          <p role="status">
            {isFavorite === 'loading'
              ? 'Checking saved status…'
              : 'Saved status unavailable.'}
          </p>
          {isFavorite === 'unavailable' && (
            <button
              type="button"
              className="rs-button"
              onClick={() => {
                heading.current?.focus();
                retrySaved?.();
              }}
            >
              Retry saved status
            </button>
          )}
        </div>
      )}
      {canUpdate && !online && (
        <OfflineState>Reconnect to save or remove this event.</OfflineState>
      )}
      {canUpdate && (
        <button
          type="button"
          className={
            'rs-button rs-morph-hold' +
            (isFavorite ? '' : ' rs-button--primary')
          }
          aria-disabled={write === 'pending' || !online}
          // The other label reserves its width, so the swap never shifts the page.
          data-morph-alt={
            isFavorite ? 'Save to favourites' : 'Remove from favourites'
          }
          onClick={(click) => {
            if (write === 'pending' || !online) return;
            if (!isFavorite) flyTo(click.currentTarget, 'favourites');
            onChangeFavourite(event.eventId, !isFavorite);
          }}
        >
          <span key={String(isFavorite)} className="rs-swap-in">
            {isFavorite ? 'Remove from favourites' : 'Save to favourites'}
          </span>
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
      return <LoadingState label="Loading regional events…" rows={4} />;
    case 'unavailable':
      return (
        <ErrorState
          title="Regional events are temporarily unavailable"
          action={
            <button type="button" className="rs-button" onClick={retry}>
              Retry
            </button>
          }
        >
          Your saved events are safe. Try again in a moment.
        </ErrorState>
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
    <div className="event-favourites__location">
      <p>
        {event.city}, {event.country} · {event.timeZone}
      </p>
      <p>
        <time dateTime={event.startDate}>{event.startDate}</time> to{' '}
        <time dateTime={event.endDate}>{event.endDate}</time>
      </p>
    </div>
  );
}

function EventLink({
  className,
  links,
  href,
  children,
}: {
  className: string;
  links: Links;
  href: string;
  children: ReactNode;
}) {
  return (
    <a
      className={className}
      href={href}
      onClick={(event) => links.follow?.(event, href)}
    >
      {children}
    </a>
  );
}
