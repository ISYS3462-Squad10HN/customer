import {
  createContext,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
} from 'react';
import type { ApiRequest } from '../../../shared/http';
import { useDialog } from '../../../shared/headless/useDialog';
import { useAsyncAction } from '../../../shared/headless/useAsyncAction';
import type { Booking } from '../model/booking.types';
import {
  cancellationKey,
  canRequestCancellation,
  postCancellation,
  readCancellation,
  saveCancellation,
} from '../services/cancellation';

export type TripCancellationAccess = {
  request: ApiRequest;
  customerId: string;
  isCurrent: () => boolean;
  subscribe?: (invalidate: () => void) => () => void;
  invalidateTrips: () => void;
};

export const TripCancellationContext =
  createContext<TripCancellationAccess | null>(null);

const noLongerActive = new Set<Booking['status']>([
  'CANCELLED_BY_CUSTOMER',
  'CANCELLED_BY_PROVIDER',
  'REJECTED',
]);

export function TripCancellation({
  id,
  access,
  booking,
  retained,
  blocked,
  refresh,
  retry,
  focusHeading,
}: {
  id: string;
  access: TripCancellationAccess;
  booking: Booking | undefined;
  retained: Booking | undefined;
  blocked: boolean;
  refresh: () => void;
  retry: () => void;
  focusHeading: () => void;
}) {
  const storageKey = cancellationKey(access.customerId, id);
  const [intent, setIntent] = useState(() => readCancellation(storageKey));
  const { busy, error, run } = useAsyncAction();
  const { titleId, dialogProps, openDialog, closeDialog } = useDialog();
  const owned =
    booking?.bookingId.toLowerCase() === id.toLowerCase() ? booking : undefined;
  const [verified, setVerified] = useState(false);
  const verifiedByRead = !blocked && (verified || Boolean(owned));
  if (verifiedByRead !== verified) setVerified(verifiedByRead);
  const observed = intent === 'unavailable' ? null : intent;
  const ownedStatus = owned?.status;
  if (
    ownedStatus === 'CANCELLATION_REQUESTED' &&
    observed?.state !== 'submitted'
  )
    setIntent({ state: 'submitted' });
  const display = owned ?? retained;
  const settled = display && noLongerActive.has(display.status);
  const pending =
    !settled &&
    (owned?.status === 'CANCELLATION_REQUESTED' ||
      observed?.state === 'submitted');
  const canSend =
    owned &&
    canRequestCancellation(owned) &&
    !pending &&
    !blocked &&
    intent !== 'unavailable';
  const previous = useRef({ access, retry });
  useLayoutEffect(() => {
    previous.current = { access, retry };
  }, [access, retry]);

  // Inbox events are only hints. Coalesce bursts and fetch the exact owned
  // order instead of applying a status asserted by a notification.
  const subscribe = access.subscribe;
  useEffect(() => {
    if (!subscribe || !verified || blocked) return;
    let timer: number | undefined;
    const stop = subscribe(() => {
      if (timer !== undefined || !previous.current.access.isCurrent()) return;
      timer = window.setTimeout(() => {
        timer = undefined;
        const current = previous.current;
        if (!current.access.isCurrent()) return;
        current.access.invalidateTrips();
        current.retry();
      }, 500);
    });
    return () => {
      stop();
      window.clearTimeout(timer);
    };
  }, [subscribe, verified, blocked]);

  // A short read-only fallback covers a disconnected notification stream.
  const polls = useRef(0);
  useEffect(() => {
    if (!owned || blocked || !pending || busy || polls.current >= 4) return;
    const timer = window.setTimeout(() => {
      const current = previous.current;
      if (!current.access.isCurrent()) return;
      polls.current++;
      current.access.invalidateTrips();
      current.retry();
    }, 2000);
    return () => window.clearTimeout(timer);
  }, [owned, blocked, pending, busy]);

  useEffect(() => {
    if (ownedStatus === 'CANCELLATION_REQUESTED')
      saveCancellation(storageKey, { state: 'submitted' });
  }, [ownedStatus, storageKey]);

  useLayoutEffect(() => {
    // Close an open dialog if a read takes away its trigger. Native focus
    // restoration cannot return to a button that is no longer rendered.
    if (!canSend && dialogProps.ref.current?.open) {
      closeDialog();
      focusHeading();
    }
  }, [canSend, closeDialog, dialogProps.ref, focusHeading]);

  function send() {
    if (!dialogProps.ref.current?.open || !canSend || !access.isCurrent())
      return;
    closeDialog();
    void run(async (signal) => {
      const saved = readCancellation(storageKey);
      if (saved === 'unavailable') {
        setIntent(saved);
        throw new Error(
          'This browser could not keep a safe cancellation retry.',
        );
      }
      if (saved?.state === 'submitted') {
        setIntent(saved);
        return;
      }
      const attempt = saved ?? {
        key: crypto.randomUUID(),
        state: 'unconfirmed' as const,
      };
      // If the request or response is interrupted, a reload must reuse
      // the same key and body. Never send without persisting that intent.
      if (!saveCancellation(storageKey, attempt)) {
        setIntent('unavailable');
        throw new Error(
          'This browser could not keep a safe cancellation retry.',
        );
      }
      setIntent(attempt);
      const outcome = await postCancellation(
        access.request,
        id,
        attempt.key,
        signal,
      );
      if (signal.aborted || !access.isCurrent()) return;
      if (outcome === 'submitted') {
        const submitted = { state: 'submitted' as const };
        // Even if storage becomes unavailable, never unlock the action in
        // this view. A reload can at worst replay the old key.
        saveCancellation(storageKey, submitted);
        setIntent(submitted);
        polls.current = 0;
      }
      access.invalidateTrips();
      refresh();
      if (outcome !== 'submitted') throw new Error(outcome);
    });
  }

  // Don't show a stored intent if an owned read failed or this is the first load.
  if (blocked || (!display && !verified)) return null;
  return (
    <div className="trips-cancellation">
      {canSend && (
        <button
          className="rs-button"
          type="button"
          disabled={busy}
          onClick={(event) => openDialog(event.currentTarget)}
        >
          {intent ? 'Retry cancellation request' : 'Request cancellation'}
        </button>
      )}
      <dialog className="trips-cancellation-dialog" {...dialogProps}>
        <h2 id={titleId}>Request cancellation?</h2>
        <p>
          The provider decides whether to cancel. A request does not cancel your
          stay or confirm a refund.
        </p>
        <div className="trips-cancellation-buttons">
          <button className="rs-button" type="button" onClick={closeDialog}>
            Keep my stay
          </button>
          <button
            className="rs-button rs-button--danger"
            type="button"
            disabled={!canSend || busy}
            onClick={send}
          >
            Send request
          </button>
        </div>
      </dialog>
      {busy && <p role="status">Sending your cancellation request…</p>}
      {!busy && display && pending && (
        <p role="status">
          Cancellation requested. Check your booking for the provider’s
          decision.
        </p>
      )}
      {!busy &&
        display &&
        !pending &&
        !settled &&
        observed?.state === 'unconfirmed' && (
          <p role="status">
            We couldn’t confirm the request. Check your booking before retrying
            the same request.
          </p>
        )}
      {!busy && !settled && intent === 'unavailable' && (
        <p role="status">Cancellation is unavailable in this browser tab.</p>
      )}
      {!busy && !settled && error && <p role="alert">{error}</p>}
    </div>
  );
}
