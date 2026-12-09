import { useEffect } from 'react';
import type { BookingService } from '../services/bookingService';
import { useRecentOrders } from '../hooks/useBookingRead';
import { ReadStatus } from './ReadStatus';
import { TripList } from './TripList';

export function RecentOrderUpdates({ service, onOpen, onUnauthorized }: { service: BookingService; onOpen: (id: string) => void; onUnauthorized: () => void }) {
  const { value, error, loading, retry } = useRecentOrders(service);
  useEffect(() => { if (error === 'unauthorized') onUnauthorized(); }, [error, onUnauthorized]);
  return <section className="trips-panel" aria-label="Recent order updates" aria-busy={loading}>
    <div className="trips-heading"><h2>Recent order updates</h2>{service.recent && !loading && !error && <button className="rs-button" type="button" onClick={retry}>Refresh updates</button>}</div>
    {!service.recent && <p role="status">Recent order recovery is not connected yet. Some unresolved orders may not appear in the booking groups. If an earlier payment is uncertain, do not pay again to recover it.</p>}
    {loading && <p role="status">Checking recent updates…</p>}
    {error && <ReadStatus error={error} retry={retry} />}
    {value && (value.length ? <TripList bookings={value} onOpen={onOpen} /> : <p>No recent order updates.</p>)}
  </section>;
}
