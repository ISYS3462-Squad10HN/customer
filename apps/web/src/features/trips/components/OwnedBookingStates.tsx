import { useEffect, useState } from 'react';
import type { ApiRequest } from '../../../shared/http';
import type { Booking } from '../model/booking.types';
import { paymentLabels } from '../model/bookingStatus';
import { readOwnedPayment } from '../services/ownedPayment';
import { BookingStates } from './BookingStates';

export function OwnedBookingStates({
  booking,
  request,
}: {
  booking: Booking;
  request?: ApiRequest;
}) {
  const [result, setResult] = useState<{ booking: Booking; label: string }>();
  const check = Boolean(
    request &&
    booking.paymentId &&
    (booking.status.startsWith('CANCEL') ||
      booking.status === 'REJECTED' ||
      booking.paymentStatus.startsWith('REFUND')),
  );
  useEffect(() => {
    if (!check || !request) return;
    const controller = new AbortController();
    void readOwnedPayment(request, booking, controller.signal)
      .then((status) => {
        if (!controller.signal.aborted)
          setResult({ booking, label: paymentLabels[status] });
      })
      .catch(() => {
        if (!controller.signal.aborted)
          setResult({ booking, label: 'Latest payment status unavailable' });
      });
    return () => controller.abort();
  }, [booking, request, check]);
  return (
    <BookingStates
      booking={booking}
      paymentLabel={
        check
          ? result?.booking === booking
            ? result.label
            : 'Checking payment status…'
          : undefined
      }
    />
  );
}
