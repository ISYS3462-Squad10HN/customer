import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
} from 'react';
import { setBadge } from '../../../shared/headless/navBadges';
import { bookingGroups, type BookingGroup } from '../model/booking.types';
import type { BookingService } from '../services/bookingService';
import { groupLabels } from '../model/bookingStatus';
import { useTrips } from '../hooks/useTrips';
import { TripGroupTabs } from '../components/TripGroupTabs';
import { TripList } from '../components/TripList';
import { focusBeforeRefresh, TripDetails } from '../components/TripDetails';
import { RecentOrderUpdates } from '../components/RecentOrderUpdates';
import { ReadStatus } from '../components/ReadStatus';
import {
  EmptyState,
  LoadingState,
  OfflineState,
} from '../../../shared/ui/StateView';
import { useOnline } from '../../../shared/headless/useOnline';
import { followPortalLink } from '../../../app/navigation';
import '../styles/trips.css';
import '../../../shared/ui/stay.css';
import { useTripsMemory } from './TripsProvider';
import type { TripsMemory } from '../model/tripsMemory';

// Only transfer focus if the user is still on the paging control.
export function finishPageFocus(
  active: unknown,
  control: Pick<HTMLButtonElement, 'focus'> | null,
  firstNew: Pick<HTMLButtonElement, 'focus'> | undefined,
  fallback: Pick<HTMLHeadingElement, 'focus'> | null,
  hasMore: boolean,
) {
  if (control && active === control) {
    if (firstNew) firstNew.focus();
    else if (!hasMore) fallback?.focus();
  }
}

// Its own component, so the page keeps no network subscription of its own.
function OfflineNotice() {
  return useOnline() ? null : <OfflineState />;
}

// Opening the Trips list is seeing the new booking.
function SeenBookings() {
  useEffect(() => setBadge('trips', 0), []);
  return null;
}

function GroupBookings({
  group,
  service,
  onOpen,
  onUnauthorized,
  memory,
  subscribe,
  isCurrent,
}: {
  group: BookingGroup;
  service: BookingService;
  onOpen: (id: string) => void;
  onUnauthorized: () => void;
  memory?: TripsMemory;
  subscribe?: (invalidate: () => void) => () => void;
  isCurrent?: () => boolean;
}) {
  const {
    items,
    partial,
    error,
    loading,
    hasMore,
    loadingMore,
    loadMore,
    retry,
    refresh,
  } = useTrips(service, group, memory);
  const heading = useRef<HTMLHeadingElement>(null);
  const section = useRef<HTMLElement>(null);
  const more = useRef<HTMLButtonElement>(null);
  const refreshControl = useRef<HTMLButtonElement>(null);
  const pendingFrom = useRef<number | null>(null);
  const detachedWithFocus = useRef(false);
  const latestRefresh = useRef(refresh);
  useLayoutEffect(() => {
    latestRefresh.current = refresh;
  }, [refresh]);
  // An authorized inbox update is only a hint, not a booking outcome.
  // Discard saved group pages and re-read the selected group with its owner.
  useEffect(() => {
    if (!subscribe || !isCurrent) return;
    let timer: number | undefined;
    const stop = subscribe(() => {
      if (!isCurrent()) return;
      bookingGroups.forEach((candidate) => memory?.forget(candidate));
      if (timer !== undefined) return;
      timer = window.setTimeout(() => {
        timer = undefined;
        if (!isCurrent()) return;
        pendingFrom.current = null;
        const active = document.activeElement;
        if (
          active instanceof HTMLElement &&
          section.current?.contains(active) &&
          active.matches('button, a[href]') &&
          active !== refreshControl.current
        )
          heading.current?.focus();
        latestRefresh.current();
      }, 500);
    });
    return () => {
      stop();
      window.clearTimeout(timer);
    };
  }, [subscribe, isCurrent, memory]);
  const bindMore = useCallback((control: HTMLButtonElement | null) => {
    // Ref detachment runs before React removes the terminal paging button.
    // Remember its focus so the following layout effect can reach the new row.
    if (control) {
      more.current = control;
      detachedWithFocus.current = false;
    } else {
      detachedWithFocus.current = document.activeElement === more.current;
    }
  }, []);
  useLayoutEffect(() => {
    if (pendingFrom.current === null || loading) return;
    const firstNew = !error
      ? section.current?.querySelectorAll<HTMLButtonElement>(
          'button[data-trip-open]',
        )[pendingFrom.current]
      : undefined;
    const active = document.activeElement;
    finishPageFocus(
      detachedWithFocus.current && active === document.body
        ? more.current
        : active,
      more.current,
      firstNew,
      heading.current,
      hasMore,
    );
    pendingFrom.current = null;
    detachedWithFocus.current = false;
  }, [items, loading, error, hasMore]);
  useLayoutEffect(() => {
    if (error === 'unauthorized') onUnauthorized();
  }, [error, onUnauthorized]);
  // Only the list is busy while a read runs, so the heading and messages stay live.
  return (
    <section
      ref={section}
      className="trips-panel"
      aria-label={groupLabels[group]}
    >
      <div className="trips-heading">
        <h2 ref={heading} tabIndex={-1}>
          {groupLabels[group]}
        </h2>
        <button
          ref={refreshControl}
          className="rs-button"
          type="button"
          aria-disabled={loading && !loadingMore}
          onClick={() => {
            if (!loading || loadingMore) {
              pendingFrom.current = null;
              focusBeforeRefresh(heading.current, refresh);
            }
          }}
        >
          Refresh bookings
        </button>
      </div>
      {error && (
        <ReadStatus
          error={error}
          retry={() => focusBeforeRefresh(heading.current, retry)}
        />
      )}
      {error && items.length > 0 && (
        <p>Showing bookings from the last successful read.</p>
      )}
      <div role="status" aria-atomic="true">
        {partial && (
          <p>
            Some bookings could not be shown. Refresh bookings to try again.
          </p>
        )}
      </div>
      {items.length > 0 && (
        <TripList bookings={items} onOpen={onOpen} busy={loading} />
      )}
      <LoadingState loading={loading} label="Loading bookings…" />
      {!loading && !error && !partial && !items.length && (
        <EmptyState
          title="No bookings in this group."
          action={
            <a
              className="rs-button rs-button--primary"
              href="/search"
              onClick={(event) => followPortalLink(event, '/search')}
            >
              Find a room
            </a>
          }
        >
          Stays appear here after you book.
        </EmptyState>
      )}
      {(hasMore || loadingMore) && (
        <button
          ref={bindMore}
          className="rs-button"
          type="button"
          aria-disabled={loadingMore || !hasMore}
          onClick={() => {
            if (!hasMore || loadingMore) return;
            pendingFrom.current = items.length;
            loadMore();
          }}
        >
          {loadingMore ? 'Loading more…' : 'Load more'}
        </button>
      )}
    </section>
  );
}

type TripsScope = {
  service: BookingService;
  sessionKey?: string;
  generation: number;
};

export function nextTripsScope(
  previous: TripsScope,
  service: BookingService,
  sessionKey?: string,
): TripsScope {
  if (previous.service === service && previous.sessionKey === sessionKey)
    return previous;
  return { service, sessionKey, generation: previous.generation + 1 };
}

type TripsPageProps = {
  service: BookingService;
  initialBookingId?: string;
  onBookingOpen?: (id: string) => void;
  requestFocus?: (target: HTMLElement) => void;
  stayTheme?: boolean;
  // A non-secret per-login identity, never a JWE or refresh token.
  sessionKey?: string;
  subscribe?: (invalidate: () => void) => () => void;
  isCurrent?: () => boolean;
};

/** SCAFFOLD [Phong / mpe1903] mount only while signed in, supply session identity
 * and a stable service; remount the route for a new authenticated deep link.
 */
export function TripsPage({
  service,
  initialBookingId,
  sessionKey,
  onBookingOpen,
  requestFocus,
  stayTheme,
  subscribe,
  isCurrent,
}: TripsPageProps) {
  const [previous, setScope] = useState<TripsScope>({
    service,
    sessionKey,
    generation: 0,
  });
  const scope = nextTripsScope(previous, service, sessionKey);
  if (scope !== previous) setScope(scope);
  // The keyed subtree clears selection, error and all read state together.
  // Do not reuse a previous account's deep link on an in-place session change.
  return (
    <TripsSession
      key={scope.generation}
      service={service}
      initialBookingId={scope.generation === 0 ? initialBookingId : undefined}
      onBookingOpen={onBookingOpen}
      requestFocus={requestFocus}
      sessionKey={sessionKey}
      stayTheme={stayTheme}
      subscribe={subscribe}
      isCurrent={isCurrent}
    />
  );
}

function TripsSession({
  service,
  initialBookingId,
  onBookingOpen,
  requestFocus,
  sessionKey,
  stayTheme,
  subscribe,
  isCurrent,
}: TripsPageProps) {
  const memory = useTripsMemory(service, sessionKey);
  const [group, setGroup] = useState<BookingGroup>(
    memory?.group ?? 'PENDING_AND_ACTIVE',
  );
  const [selected, setSelected] = useState<string | null>(
    initialBookingId ?? null,
  );
  const [unauthorized, setUnauthorized] = useState(memory?.refused ?? false);
  const page = useRef<HTMLDivElement>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const opener = useRef<HTMLElement | null>(null);
  const onUnauthorized = useCallback(() => {
    memory?.refuse();
    opener.current = null;
    setSelected(null);
    title.current?.focus();
    setUnauthorized(true);
  }, [memory]);
  useLayoutEffect(() => {
    const id = memory?.returnTo;
    if (!id || !page.current) return;
    const target =
      [
        ...page.current.querySelectorAll<HTMLButtonElement>('[data-trip-open]'),
      ].find((control) => control.dataset.tripOpen === id) ?? title.current;
    if (target) {
      target.focus();
      requestFocus?.(target);
    }
  }, [memory, requestFocus]);
  function open(id: string) {
    if (onBookingOpen) {
      memory?.rememberOpener(id);
      onBookingOpen(id);
      return;
    }
    opener.current =
      document.activeElement instanceof HTMLElement
        ? document.activeElement
        : null;
    setSelected(id);
  }
  function close() {
    setSelected(null);
    if (opener.current?.isConnected) opener.current.focus();
    else title.current?.focus();
  }
  return (
    <div className={stayTheme ? 'trips-page rs-stay' : 'trips-page'} ref={page}>
      <header>
        <p className="trips-eyebrow">Booking history</p>
        <h1 ref={title} tabIndex={-1}>
          My trips
        </h1>
        <p>View your reservations, payment status and review history.</p>
      </header>
      <OfflineNotice />
      <SeenBookings />
      {unauthorized ? (
        <ReadStatus error="unauthorized" retry={() => undefined} />
      ) : (
        <>
          <TripGroupTabs
            group={group}
            onChange={(value) => {
              setGroup(value);
              memory?.selectGroup(value);
              setSelected(null);
            }}
          />
          {selected && (
            <TripDetails
              key={selected}
              id={selected}
              service={service}
              onClose={close}
              onUnauthorized={onUnauthorized}
            />
          )}
          <GroupBookings
            key={group}
            group={group}
            service={service}
            onOpen={open}
            onUnauthorized={onUnauthorized}
            memory={memory}
            subscribe={subscribe}
            isCurrent={isCurrent}
          />
          <RecentOrderUpdates
            service={service}
            onOpen={open}
            onUnauthorized={onUnauthorized}
          />
        </>
      )}
    </div>
  );
}
