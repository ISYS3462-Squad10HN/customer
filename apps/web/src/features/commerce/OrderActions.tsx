import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { followPortalLink } from '../../app/navigation';
import { useDialog } from '../../shared/headless/useDialog';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { useOnline } from './session';
import type { Booking } from '../trips/model/booking.types';
import type { TripActionProps } from '../trips/components/TripDetails';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import { api } from './commerceService';

type Payment = Pick<
  Booking,
  'paymentId' | 'bookingId' | 'amountMinor' | 'currency'
> & {
  purpose: string;
  status: string;
  refundedAmountMinor: number;
  authorizedAt?: string;
  capturedAt?: string;
  releasedAt?: string;
  paidOutAt?: string;
  demoAuthorization?: string;
  refundedAt?: string;
};

function useOrderPolling(booking: Booking | undefined, refresh: () => void) {
  const online = useOnline();
  const retries = useRef(0);
  useEffect(() => {
    if (!online || !booking) return;
    if (
      ![
        'RECONCILING_DISPATCH',
        'AWAITING_PROVIDER',
        'CANCELLATION_REQUESTED',
      ].includes(booking.status) &&
      booking.paymentStatus !== 'REFUND_PENDING'
    ) {
      retries.current = 0;
      return;
    }
    if (retries.current >= 4) return;
    const timer = setTimeout(() => {
      retries.current++;
      refresh();
    }, 2000);
    return () => clearTimeout(timer);
  }, [online, booking, refresh]);
}

export function OrderActions({ booking, refresh, retry }: TripActionProps) {
  useOrderPolling(booking, retry);
  if (!booking) return null;
  return <OwnedActions booking={booking} refresh={refresh} />;
}

function OwnedActions({
  booking,
  refresh,
}: {
  booking: Booking;
  refresh: () => void;
}) {
  const { dialogProps, titleId, openDialog, closeDialog } = useDialog();
  const { bookingId, paymentId, status } = booking;
  const { run, busy, error } = useAsyncAction();
  const [notice, setNotice] = useState('');
  // Names the request in flight, so a disabled control is never left unexplained.
  const [working, setWorking] = useState('');
  const [payment, setPayment] = useState<Payment>();
  const online = useOnline();
  const pending = [
    'RECONCILING_DISPATCH',
    'AWAITING_PROVIDER',
    'CANCELLATION_REQUESTED',
  ].includes(status);

  const panel = document.getElementById('demo-outcomes');
  function showPayment() {
    setWorking('Loading payment details…');
    void run(async (signal) => {
      const result = await api<Payment>('payments/' + paymentId, signal);
      if (
        result?.purpose !== 'BOOKING' ||
        result.paymentId !== paymentId ||
        result.bookingId !== bookingId ||
        result.currency !== booking.currency ||
        result.amountMinor !== booking.amountMinor ||
        // An order shows held money as still processing.
        (result.status === 'AUTHORIZED' ? 'PROCESSING' : result.status) !==
          booking.paymentStatus ||
        !Number.isSafeInteger(result.refundedAmountMinor) ||
        result.refundedAmountMinor < 0 ||
        result.refundedAmountMinor > booking.amountMinor
      )
        throw new Error(
          'Payment details do not match. Refresh the order and try again.',
        );
      setPayment(result);
    });
  }
  function simulate(outcome: string) {
    setWorking('Sending the provider response…');
    void run(async (signal) => {
      await api('demo/bookings/' + bookingId + '/outcome', signal, { outcome });
      setWorking('');
      setNotice('Provider response sent. Checking order status…');
      await new Promise((resolve) => setTimeout(resolve, 2100));
      if (!signal.aborted) refresh();
    });
  }
  const checkout = '/checkout?reconcile=' + bookingId;
  const canCancel = [
    'PENDING_APPROVAL',
    'CONFIRMED',
    'AWAITING_PROVIDER',
    'RECONCILING_DISPATCH',
  ].includes(status);
  return (
    <>
      {paymentId && (
        <button
          className="rs-button"
          type="button"
          disabled={busy || (!online && !payment)}
          onClick={payment ? () => setPayment(undefined) : showPayment}
        >
          {payment ? 'Hide payment details' : 'View payment details'}
        </button>
      )}
      {payment && (
        <dl className="trips-detail-grid" aria-label="Payment details">
          <div>
            <dt>Payment ID</dt>
            <dd>{payment.paymentId}</dd>
          </div>
          <div>
            <dt>Amount captured</dt>
            <dd>
              {formatBookingMoney(
                payment.currency,
                payment.capturedAt ? payment.amountMinor : 0,
              )}
            </dd>
          </div>
          <div>
            <dt>Amount refunded</dt>
            <dd>
              {formatBookingMoney(
                payment.currency,
                payment.refundedAmountMinor,
              )}
            </dd>
          </div>
          {payment.demoAuthorization === 'SUCCESS' && (
            <div>
              <dt>Authorization</dt>
              <dd>Approved</dd>
            </div>
          )}
          {payment.authorizedAt && (
            <div>
              <dt>Held on</dt>
              <dd>{new Date(payment.authorizedAt).toLocaleString()}</dd>
            </div>
          )}
          {payment.capturedAt && (
            <div>
              <dt>Captured on</dt>
              <dd>{new Date(payment.capturedAt).toLocaleString()}</dd>
            </div>
          )}
          {payment.releasedAt && (
            <div>
              <dt>Released to provider</dt>
              <dd>{new Date(payment.releasedAt).toLocaleString()}</dd>
            </div>
          )}
          {(payment.paidOutAt || payment.status === 'RELEASED') && (
            <div>
              <dt>Bank payout (test mode)</dt>
              <dd>
                {payment.paidOutAt
                  ? new Date(payment.paidOutAt).toLocaleString()
                  : 'Not paid yet'}
              </dd>
            </div>
          )}
          {payment.refundedAt && (
            <div>
              <dt>Refunded on</dt>
              <dd>{new Date(payment.refundedAt).toLocaleString()}</dd>
            </div>
          )}
        </dl>
      )}
      {canCancel && (
        <button
          className="rs-button"
          type="button"
          disabled={!online || busy}
          onClick={(e) => openDialog(e.currentTarget)}
        >
          Request cancellation
        </button>
      )}
      <dialog className="purchase-dialog" {...dialogProps}>
        <h2 id={titleId}>Request cancellation?</h2>
        <p>
          The provider decides whether to cancel the booking and authorize a
          refund. Your stay remains active until the provider responds.
        </p>
        <div className="purchase-actions">
          <button className="rs-button" type="button" onClick={closeDialog}>
            Keep my stay
          </button>
          <button
            className="rs-button rs-button--danger"
            type="button"
            onClick={() => {
              closeDialog();
              setWorking('Sending your cancellation request…');
              void run(async (signal) => {
                const key = 'roomscanner:cancel:' + bookingId;
                const attempt =
                  sessionStorage.getItem(key) ?? crypto.randomUUID();
                sessionStorage.setItem(key, attempt);
                const accepted = await api<{
                  bookingId: string;
                  status: string;
                }>(
                  'bookings/' + bookingId + '/cancellation-requests',
                  signal,
                  {},
                  attempt,
                );
                if (
                  accepted?.bookingId !== bookingId ||
                  accepted.status !== 'CANCELLATION_REQUESTED'
                )
                  throw new Error(
                    'Check the booking before retrying cancellation.',
                  );
                sessionStorage.removeItem(key);
                setNotice(
                  'Cancellation requested. Check for the provider’s decision.',
                );
                refresh();
              });
            }}
          >
            Send request
          </button>
        </div>
      </dialog>
      {busy && working ? (
        <p role="status">{working}</p>
      ) : (
        notice && <p role="status">{notice}</p>
      )}
      {error && <p role="alert">{error}</p>}
      {pending && (
        <p role="status">Waiting for the provider. Refresh to check again.</p>
      )}
      {status === 'RECONCILING_PAYMENT' && paymentId && (
        <a
          href={checkout}
          onClick={(event) => followPortalLink(event, checkout)}
        >
          Check payment in Checkout
        </a>
      )}
      {panel &&
        (status === 'PENDING_APPROVAL' || status === 'CONFIRMED') &&
        createPortal(
          <aside
            className="rs-stay purchase-simulator"
            aria-label="Local demo controls"
          >
            <strong>Simulate a response</strong>
            <div className="purchase-actions">
              {status === 'CONFIRMED' ? (
                <button
                  className="rs-button"
                  type="button"
                  disabled={busy || !online}
                  onClick={() => simulate('CANCELLED_BY_PROVIDER')}
                >
                  Provider cancels
                </button>
              ) : (
                <>
                  <button
                    className="rs-button"
                    type="button"
                    disabled={busy || !online}
                    onClick={() => simulate('CONFIRMED')}
                  >
                    Provider confirms
                  </button>
                  <button
                    className="rs-button"
                    type="button"
                    disabled={busy || !online}
                    onClick={() => simulate('REJECTED')}
                  >
                    Provider rejects
                  </button>
                </>
              )}
            </div>
          </aside>,
          panel,
        )}
    </>
  );
}
