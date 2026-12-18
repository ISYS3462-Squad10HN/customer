import { StrictMode, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { CustomerPortal } from '../../src/app/CustomerPortal';
import { navigate } from '../../src/app/navigation';
import type { Booking } from '../../src/features/trips/model/booking.types';
import { BookingReadError } from '../../src/features/trips/services/bookingService';
import type { BookingService } from '../../src/features/trips/services/bookingService';
import {
  bookingId,
  eligibleBooking,
  fixtureRuntime,
  sampleReview,
} from './fixtures';
import '../../src/app/styles.css';
import './styles.css';

let owner = 'a';
let tripsRefused = false;
export const counts = { list: 0, detail: 0 };
const bookings: BookingService = {
  async list(request) {
    request.signal.throwIfAborted();
    if (tripsRefused) throw new BookingReadError('unauthorized');
    counts.list++;
    const items =
      owner === 'a'
        ? [bookingId, eligibleBooking]
            .map(snapshot)
            .filter((b) =>
              request.group === 'NOT_REVIEWED'
                ? !b.reviewId
                : request.group === 'PAST'
                  ? !!b.reviewId
                  : true,
            )
        : [];
    return { items, nextCursor: null };
  },
  async detail(id, signal) {
    signal.throwIfAborted();
    if (tripsRefused) throw new BookingReadError('unauthorized');
    counts.detail++;
    if (owner !== 'a' || ![bookingId, eligibleBooking].includes(id))
      throw new BookingReadError('not-found');
    return snapshot(id);
  },
};
function snapshot(id: string): Booking {
  const review = [...fixtureRuntime.rows.values()].find(
    (r) => r.bookingId === id,
  );
  return {
    bookingId: id,
    providerId: sampleReview.providerId,
    roomId: sampleReview.providerId,
    providerName: 'Synthetic compatible stay',
    roomName:
      review?.overall === 2 ? 'Refreshed review projection' : 'Synthetic room',
    checkInDate: '2027-01-12',
    checkOutDate: '2027-01-15',
    roomQuantity: 1,
    adults: 2,
    children: 0,
    status: 'CONFIRMED',
    paymentStatus: 'CAPTURED',
    amountMinor: 5500,
    currency: 'USD',
    reviewId: review?.reviewId ?? null,
  };
}
const reviews = {
  service: fixtureRuntime.service,
  eligibility: fixtureRuntime.eligibility,
};
function Preview() {
  const [signedIn, signIn] = useState(true);
  const [generation, nextLogin] = useState(1);
  return (
    <>
      <aside
        className="reviews-fixture"
        aria-label="Synthetic fixture controls"
      >
        <p>
          <strong>Local portal fixture · synthetic data only.</strong> Reviews,
          eligibility, identity and Commerce projections are simulated. No
          PP/PMS connection.
        </p>
        <div>
          <button className="rs-button" onClick={fixtureRuntime.holdNextWrite}>
            Hold next write
          </button>
          <button className="rs-button" onClick={fixtureRuntime.releaseWrite}>
            Release write
          </button>
          <button
            className="rs-button"
            onClick={() => {
              owner = owner === 'a' ? 'b' : 'a';
              fixtureRuntime.account(owner);
              nextLogin((n) => n + 1);
            }}
          >
            Switch synthetic account
          </button>
          <button
            className="rs-button"
            onClick={() => {
              tripsRefused = true;
              navigate('/trips');
            }}
          >
            Refuse Trips session
          </button>
          <button
            className="rs-button"
            onClick={() => {
              fixtureRuntime.scenario('unauthorized');
              navigate('/account/reviews');
            }}
          >
            Refuse Reviews session
          </button>
          <button
            className="rs-button"
            onClick={() => {
              tripsRefused = false;
              fixtureRuntime.scenario('normal');
              signIn(true);
              nextLogin((n) => n + 1);
            }}
          >
            New synthetic login
          </button>
        </div>
      </aside>
      <CustomerPortal
        onUnauthorized={() => signIn(false)}
        session={
          signedIn
            ? {
                status: 'signed-in',
                sessionKey: `fixture-${owner}-${generation}`,
                admin: false,
                premium: false,
                bookings,
                reviews,
              }
            : { status: 'signed-out' }
        }
      />
    </>
  );
}
const root = document.getElementById('root');
if (root)
  createRoot(root).render(
    <StrictMode>
      <Preview />
    </StrictMode>,
  );
