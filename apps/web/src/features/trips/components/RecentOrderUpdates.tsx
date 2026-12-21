import { useLayoutEffect, useRef } from 'react';
import { focusBeforeRefresh } from './TripDetails';
import type { BookingService } from '../services/bookingService';
import { useRecentOrders } from '../hooks/useBookingRead';
import { ReadStatus } from './ReadStatus';
import { TripList } from './TripList';
import { LoadingState } from '../../../shared/ui/StateView';

export function RecentOrderUpdates({
  service,
  onOpen,
  onUnauthorized,
}: {
  service: BookingService;
  onOpen: (id: string) => void;
  onUnauthorized: () => void;
}) {
  const { value, error, loading, retry } = useRecentOrders(service);
  const heading = useRef<HTMLHeadingElement>(null);
  const refresh = () => focusBeforeRefresh(heading.current, retry);
  useLayoutEffect(() => {
    if (error === 'unauthorized') onUnauthorized();
  }, [error, onUnauthorized]);
  return (
    <section
      className="trips-panel"
      aria-label="Recent order updates"
      aria-busy={loading}
    >
      <div className="trips-heading">
        <h2 ref={heading} tabIndex={-1}>
          Recent order updates
        </h2>
        {service.recent && !loading && !error && (
          <button className="rs-button" type="button" onClick={refresh}>
            Refresh updates
          </button>
        )}
      </div>
      {service.recent && (
        <p>
          Fixture only. Recent-order discovery is not connected to Commerce.
        </p>
      )}
      {!service.recent && (
        <p role="status">
          Recent order recovery is not connected yet. Some unresolved orders may
          not appear in the booking groups. If an earlier payment is uncertain,
          do not pay again to recover it.
        </p>
      )}
      {loading && <LoadingState label="Checking recent updates…" rows={2} />}
      {error && <ReadStatus error={error} retry={refresh} />}
      {value &&
        (value.length ? (
          <TripList bookings={value} onOpen={onOpen} />
        ) : (
          <p role="status">No recent order updates.</p>
        ))}
    </section>
  );
}
