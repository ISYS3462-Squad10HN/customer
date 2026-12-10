import { useCallback, useEffect, useRef, useState } from 'react';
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

function GroupBookings({ group, service, onOpen, onUnauthorized }: { group: BookingGroup; service: BookingService; onOpen: (id: string) => void; onUnauthorized: () => void }) {
  const { items, error, loading, hasMore, loadingMore, loadMore, retry, refresh } = useTrips(service, group);
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { if (error === 'unauthorized') onUnauthorized(); }, [error, onUnauthorized]);
  return <section className="trips-panel" aria-label={groupLabels[group]} aria-busy={loading}>
    <div className="trips-heading"><h2 ref={heading} tabIndex={-1}>{groupLabels[group]}</h2><button className="rs-button" type="button" aria-disabled={loading && !loadingMore} onClick={() => { if (!loading || loadingMore) focusBeforeRefresh(heading.current, refresh); }}>Refresh bookings</button></div>
    {error && <ReadStatus error={error} retry={() => focusBeforeRefresh(heading.current, retry)} />}
    {items.length > 0 && <TripList bookings={items} onOpen={onOpen} />}
    {loading && <p role="status">Loading bookings…</p>}
    {!loading && !error && !items.length && <p role="status">No bookings in this group.</p>}
    {(hasMore || loadingMore) && <button className="rs-button" type="button" aria-disabled={loadingMore} onClick={() => { if (!loadingMore) focusBeforeRefresh(heading.current, loadMore); }}>{loadingMore ? 'Loading more…' : 'Load more'}</button>}
  </section>;
}

/** SCAFFOLD [Phong / mpe1903] wire authenticated route; remount on session identity change. */
export function TripsPage({ service, initialBookingId }: { service: BookingService; initialBookingId?: string }) {
  const [group, setGroup] = useState<BookingGroup>('PENDING_AND_ACTIVE');
  const [selected, setSelected] = useState<string | null>(initialBookingId ?? null);
  const [unauthorized, setUnauthorized] = useState(false);
  const title = useRef<HTMLHeadingElement>(null);
  const opener = useRef<HTMLElement | null>(null);
  const onUnauthorized = useCallback(() => {
    title.current?.focus();
    setUnauthorized(true);
  }, []);
  function open(id: string) {
    opener.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    setSelected(id);
  }
  function close() {
    setSelected(null);
    if (opener.current?.isConnected) opener.current.focus(); else title.current?.focus();
  }
  return <div className="trips-page">
    <header><p className="trips-eyebrow">Booking history</p><h1 ref={title} tabIndex={-1}>My Trips</h1><p>View your reservations, payment status and review history.</p></header>
    {unauthorized ? <ReadStatus error="unauthorized" retry={() => undefined} /> : <>
      <TripGroupTabs group={group} onChange={value => { setGroup(value); setSelected(null); }} />
      {selected && <TripDetails key={selected} id={selected} service={service} onClose={close} onUnauthorized={onUnauthorized} />}
      <GroupBookings key={group} group={group} service={service} onOpen={open} onUnauthorized={onUnauthorized} />
      <RecentOrderUpdates service={service} onOpen={open} onUnauthorized={onUnauthorized} />
    </>}
  </div>;
}
