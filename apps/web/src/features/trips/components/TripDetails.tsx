import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useRef,
  type ComponentType,
} from 'react';
import type { ReactNode } from 'react';
import type { Booking } from '../model/booking.types';
import type { BookingService } from '../services/bookingService';
import { useBookingRead } from '../hooks/useBookingRead';
import { formatBookingMoney } from '../model/bookingMoney';
import { reviewStatus } from '../model/bookingStatus';
import { OwnedBookingStates } from './OwnedBookingStates';
import { BookingStates } from './BookingStates';
import { ReadStatus } from './ReadStatus';
import { TripCancellation, TripCancellationContext } from './TripCancellation';
import { LoadingState } from '../../../shared/ui/StateView';
import { flyTo } from '../../../shared/headless/motion';
import { setBadge } from '../../../shared/headless/navBadges';

// A read-only portal does not load the Commerce demo or its simulator.
export type TripActionProps = {
  booking: Booking | undefined;
  refresh: () => void;
  retry: () => void;
};
export const TripActions = createContext<ComponentType<TripActionProps> | null>(
  null,
);

// A normal portal supplies payment recovery separately; demo actions replace both.
export const TripPaymentAction =
  createContext<ComponentType<TripActionProps> | null>(null);

// Focus the persistent heading before the read removes a refresh or retry button.
export function focusBeforeRefresh(
  heading: Pick<HTMLHeadingElement, 'focus'> | null,
  retry: () => void,
) {
  heading?.focus();
  retry();
}

export function TripDetails({
  id,
  service,
  onClose,
  onUnauthorized,
  renderReviewEntry,
  reviewRevision,
  requestFocus,
}: {
  id: string;
  service: BookingService;
  onClose: () => void;
  onUnauthorized: () => void;
  renderReviewEntry?: (booking: Booking) => ReactNode;
  reviewRevision?: number;
  requestFocus?: (target: HTMLElement) => void;
}) {
  const load = useCallback(
    (signal: AbortSignal) => service.detail(id, signal),
    [service, id],
  );
  const {
    value: booking,
    retainedValue,
    loading,
    error,
    retry,
  } = useBookingRead(load, reviewRevision);
  // A rejection is final, so a provider that has not issued an ID never will.
  const rejectedWithoutReference =
    booking?.status === 'REJECTED' &&
    booking.pmsBookingId == null &&
    booking.providerBookingId == null;
  const heading = useRef<HTMLHeadingElement>(null);
  const panel = useRef<HTMLElement>(null);
  const closeControl = useRef<HTMLButtonElement>(null);
  const cancellation = useContext(TripCancellationContext);
  const hasActionOverride = useContext(TripActions) !== null;
  const refresh = () => focusBeforeRefresh(heading.current, retry);
  // Background reads temporarily unmount owned details and actions. Keep
  // focus on the persistent heading only when a focused control would vanish.
  const backgroundRefresh = () => {
    const active = document.activeElement;
    if (
      active instanceof HTMLElement &&
      panel.current?.contains(active) &&
      active !== closeControl.current &&
      active.matches('button, a[href], input, select, textarea') &&
      !active.closest('dialog[open]')
    )
      heading.current?.focus();
    retry();
  };
  // Celebrate only a confirmation a read has just shown, never a click or a receipt.
  const lastStatus = useRef<Booking['status']>(undefined);
  useEffect(() => {
    if (!booking) return;
    const before = lastStatus.current;
    lastStatus.current = booking.status;
    if (!before || before === 'CONFIRMED' || booking.status !== 'CONFIRMED')
      return;
    setBadge('trips', 1);
    if (heading.current) flyTo(heading.current, 'trips');
  }, [booking]);
  useEffect(() => {
    const target = heading.current;
    if (!target) return;
    if (requestFocus) requestFocus(target);
    else target.focus();
  }, [requestFocus]);
  useLayoutEffect(() => {
    if (error === 'unauthorized') onUnauthorized();
  }, [error, onUnauthorized]);
  // Only the retained status is busy while a read runs, so the heading stays live.
  return (
    <section ref={panel} className="trips-panel" aria-label="Order details">
      <div className="trips-heading">
        <h2 ref={heading} tabIndex={-1}>
          Order details
        </h2>
        <button
          ref={closeControl}
          type="button"
          className="rs-button"
          onClick={onClose}
        >
          Close details
        </button>
      </div>
      <LoadingState loading={loading} label="Checking latest order status…" />
      {error && <ReadStatus error={error} retry={refresh} />}
      {retainedValue && (
        <div
          className="trips-retained-details"
          aria-busy={loading || undefined}
        >
          <p>Showing the last valid order status.</p>
          <h3>{retainedValue.providerName || 'Accommodation'}</h3>
          <BookingStates booking={retainedValue} />
          <p>
            {formatBookingMoney(
              retainedValue.currency,
              retainedValue.amountMinor,
            )}
          </p>
        </div>
      )}
      {booking && (
        <>
          <h3>{booking.providerName || 'Accommodation'}</h3>
          <OwnedBookingStates
            booking={booking}
            request={hasActionOverride ? undefined : cancellation?.request}
          />
          <dl className="trips-detail-grid">
            <div>
              <dt>CP order ID</dt>
              <dd>{booking.bookingId}</dd>
            </div>
            <div>
              <dt>Provider booking ID</dt>
              <dd>
                {booking.providerBookingId ??
                  (rejectedWithoutReference
                    ? 'Not applicable'
                    : 'Not yet assigned')}
              </dd>
            </div>
            <div>
              <dt>Room</dt>
              <dd>{booking.roomName || 'Room details pending'}</dd>
            </div>
            <div>
              <dt>Stay</dt>
              <dd>
                {booking.checkInDate} to {booking.checkOutDate}
              </dd>
            </div>
            <div>
              <dt>Guests / rooms</dt>
              <dd>
                {booking.adults} {booking.adults === 1 ? 'adult' : 'adults'}
                {booking.children > 0 && (
                  <>
                    , {booking.children}{' '}
                    {booking.children === 1 ? 'child' : 'children'}
                  </>
                )}
                {' / '}
                {booking.roomQuantity}{' '}
                {booking.roomQuantity === 1 ? 'room' : 'rooms'}
              </dd>
            </div>
            <div>
              <dt>Total</dt>
              <dd>
                {formatBookingMoney(booking.currency, booking.amountMinor)}
              </dd>
            </div>
            <div>
              <dt>Review</dt>
              <dd>{reviewStatus(booking)}</dd>
            </div>
          </dl>
          {renderReviewEntry?.(booking)}
        </>
      )}
      <TripActions.Consumer>
        {(Actions) =>
          Actions ? (
            <Actions booking={booking} refresh={refresh} retry={retry} />
          ) : (
            <>
              <TripPaymentAction.Consumer>
                {(PaymentAction) =>
                  PaymentAction && (
                    <PaymentAction
                      booking={booking}
                      refresh={refresh}
                      retry={retry}
                    />
                  )
                }
              </TripPaymentAction.Consumer>
              {cancellation && (
                <TripCancellation
                  id={id}
                  access={cancellation}
                  booking={booking}
                  retained={retainedValue}
                  blocked={Boolean(error && !retainedValue)}
                  refresh={refresh}
                  retry={backgroundRefresh}
                  focusHeading={() => heading.current?.focus()}
                />
              )}
            </>
          )
        }
      </TripActions.Consumer>
      {booking && (
        <button className="rs-button" type="button" onClick={refresh}>
          Refresh order status
        </button>
      )}
    </section>
  );
}
