import { useCallback, useLayoutEffect, useRef, useState } from 'react';
import type { BookingGroup } from '../model/booking.types';
import type { BookingService } from '../services/bookingService';
import { groupLabels } from '../model/bookingStatus';
import { useTrips } from '../hooks/useTrips';
import { TripGroupTabs } from '../components/TripGroupTabs';
import { TripList } from '../components/TripList';
import { focusBeforeRefresh, TripDetails } from '../components/TripDetails';
import { RecentOrderUpdates } from '../components/RecentOrderUpdates';
import { ReadStatus } from '../components/ReadStatus';
import '../styles/trips.css';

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

function GroupBookings({
  group,
  service,
  onOpen,
  onUnauthorized,
}: {
  group: BookingGroup;
  service: BookingService;
  onOpen: (id: string) => void;
  onUnauthorized: () => void;
}) {
  const {
    items,
    error,
    loading,
    hasMore,
    loadingMore,
    loadMore,
    retry,
    refresh,
  } = useTrips(service, group);
  const heading = useRef<HTMLHeadingElement>(null);
  const section = useRef<HTMLElement>(null);
  const more = useRef<HTMLButtonElement>(null);
  const [pendingFrom, setPendingFrom] = useState<number | null>(null);
  useLayoutEffect(() => {
    if (pendingFrom === null || loading) return;
    const firstNew = !error
      ? section.current?.querySelectorAll<HTMLButtonElement>(
          'button[data-trip-open]',
        )[pendingFrom]
      : undefined;
    finishPageFocus(
      document.activeElement,
      more.current,
      firstNew,
      heading.current,
      hasMore,
    );
    setPendingFrom(null);
  }, [pendingFrom, loading, error, hasMore]);
  useLayoutEffect(() => {
    if (error === 'unauthorized') onUnauthorized();
  }, [error, onUnauthorized]);
  return (
    <section
      ref={section}
      className="trips-panel"
      aria-label={groupLabels[group]}
      aria-busy={loading}
    >
      <div className="trips-heading">
        <h2 ref={heading} tabIndex={-1}>
          {groupLabels[group]}
        </h2>
        <button
          className="rs-button"
          type="button"
          aria-disabled={loading && !loadingMore}
          onClick={() => {
            if (!loading || loadingMore) {
              setPendingFrom(null);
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
      {items.length > 0 && <TripList bookings={items} onOpen={onOpen} />}
      {loading && <p role="status">Loading bookings…</p>}
      {!loading && !error && !items.length && (
        <p role="status">No bookings in this group.</p>
      )}
      {(hasMore || loadingMore || pendingFrom !== null) && (
        <button
          ref={more}
          className="rs-button"
          type="button"
          aria-disabled={loadingMore || !hasMore}
          onClick={() => {
            if (!hasMore || loadingMore) return;
            setPendingFrom(items.length);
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
  // A non-secret per-login identity, never a JWE or refresh token.
  sessionKey?: string;
};

/** SCAFFOLD [Phong / mpe1903] mount only while signed in, supply session identity
 * and a stable service; remount the route for a new authenticated deep link.
 */
export function TripsPage({
  service,
  initialBookingId,
  sessionKey,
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
    />
  );
}

function TripsSession({ service, initialBookingId }: TripsPageProps) {
  const [group, setGroup] = useState<BookingGroup>('PENDING_AND_ACTIVE');
  const [selected, setSelected] = useState<string | null>(
    initialBookingId ?? null,
  );
  const [unauthorized, setUnauthorized] = useState(false);
  const title = useRef<HTMLHeadingElement>(null);
  const opener = useRef<HTMLElement | null>(null);
  const onUnauthorized = useCallback(() => {
    opener.current = null;
    setSelected(null);
    title.current?.focus();
    setUnauthorized(true);
  }, []);
  function open(id: string) {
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
    <div className="trips-page">
      <header>
        <p className="trips-eyebrow">Booking history</p>
        <h1 ref={title} tabIndex={-1}>
          My Trips
        </h1>
        <p>View your reservations, payment status and review history.</p>
      </header>
      {unauthorized ? (
        <ReadStatus error="unauthorized" retry={() => undefined} />
      ) : (
        <>
          <TripGroupTabs
            group={group}
            onChange={(value) => {
              setGroup(value);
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
