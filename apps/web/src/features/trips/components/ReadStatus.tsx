import type { BookingReadErrorKind } from '../services/bookingService';

export function ReadStatus({
  error,
  retry,
}: {
  error: BookingReadErrorKind;
  retry: () => void;
}) {
  const messages: Record<BookingReadErrorKind, string> = {
    unauthorized:
      'Your session is no longer available. Sign in again to view your orders.',
    'not-found': 'This order is not available to your account.',
    unavailable: 'Booking information is temporarily unavailable.',
    invalid: 'Booking information could not be verified.',
  };
  return (
    <div className="rs-status rs-status--error" role="status">
      <p>{messages[error]}</p>
      {error !== 'unauthorized' && error !== 'not-found' && (
        <button type="button" className="rs-button" onClick={retry}>
          Retry
        </button>
      )}
    </div>
  );
}
