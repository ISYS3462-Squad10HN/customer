import { useCallback, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import type { Booking } from '../model/booking.types';
import type { PortalPageProps } from '../../../app/App';
import { followPortalLink } from '../../../app/navigation';
import { readPortalUrl } from '../../../app/routes';
import type { BookingService } from '../services/bookingService';
import { TripDetails } from '../components/TripDetails';
import { ReadStatus } from '../components/ReadStatus';
import { nextTripsScope, TripsPage } from './TripsPage';
import { useTripsMemory } from './TripsProvider';

type TripsRouteProps = PortalPageProps & {
  service: BookingService;
  // Non-secret identity for one login; stable for that login, changed on replacement.
  sessionKey: string;
  renderReviewEntry?: (booking: Booking) => ReactNode;
  reviewRevision?: number;
  subscribe?: (invalidate: () => void) => () => void;
  isCurrent?: () => boolean;
};

/** Slots for #173's `trips` and `order` pages. The shell owns session access.
 * #14 supplies the authenticated transport; #174 links the original CP order here.
 */
export function TripsListRoute({
  navigate,
  service,
  sessionKey,
  requestFocus,
  subscribe,
  isCurrent,
}: TripsRouteProps) {
  return (
    <TripsPage
      service={service}
      sessionKey={sessionKey}
      requestFocus={requestFocus}
      subscribe={subscribe}
      isCurrent={isCurrent}
      stayTheme
      onBookingOpen={(id) => navigate(`/trips/${encodeURIComponent(id)}`)}
    />
  );
}

export function orderIdFromHref(href: string): string | undefined {
  const pathname = readPortalUrl(href)?.pathname.replace(/\/$/, '');
  const match = pathname?.match(
    /^\/trips\/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/i,
  );
  return match?.[1];
}

export function TripsOrderRoute({ href, ...props }: TripsRouteProps) {
  const id = orderIdFromHref(href);
  return <OwnedOrderRoute key={id ?? 'invalid'} id={id} {...props} />;
}

function OwnedOrderRoute({
  id,
  navigate,
  service,
  sessionKey,
  renderReviewEntry,
  reviewRevision,
  requestFocus,
}: Omit<TripsRouteProps, 'href'> & { id?: string }) {
  const [previous, setScope] = useState<ReturnType<typeof nextTripsScope>>({
    service,
    sessionKey,
    generation: 0,
  });
  const scope = nextTripsScope(previous, service, sessionKey);
  if (scope !== previous) setScope(scope);
  const [unauthorized, setUnauthorized] = useState(false);
  const memory = useTripsMemory(service, sessionKey);
  const heading = useRef<HTMLHeadingElement>(null);
  const onUnauthorized = useCallback(() => {
    memory?.refuse();
    heading.current?.focus();
    setUnauthorized(true);
  }, [memory]);
  return (
    <div className="trips-page rs-stay">
      <h1 ref={heading} tabIndex={-1}>
        My trips
      </h1>
      {scope.generation > 0 ? (
        <p role="status">
          Your session changed. Return to Trips to load your orders.
        </p>
      ) : unauthorized || memory?.refused ? (
        <ReadStatus error="unauthorized" retry={() => undefined} />
      ) : id ? (
        <TripDetails
          id={id}
          service={service}
          onClose={() => navigate('/trips')}
          onUnauthorized={onUnauthorized}
          renderReviewEntry={renderReviewEntry}
          reviewRevision={reviewRevision}
          requestFocus={requestFocus}
        />
      ) : (
        <p role="status">This order link is not valid.</p>
      )}
      <a href="/trips" onClick={(event) => followPortalLink(event, '/trips')}>
        Back to Trips
      </a>
    </div>
  );
}
