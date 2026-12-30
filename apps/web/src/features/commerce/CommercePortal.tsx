import type { PortalPages, PortalPageProps } from '../../app/App';
import { Trips as PortalTrips, useLogin } from '../../app/CustomerPortal';
import { PortalRoot } from '../../app/PortalRoot';
import { TripActions } from '../trips/components/TripDetails';
import { OrderActions } from './OrderActions';
import { isId } from './commerceService';
import { CheckoutPage, PaymentRecovery } from './CheckoutPage';
import { PremiumPage } from './PremiumPage';
import {
  PartnerHistoryPage,
  PartnerOrderPage,
  PartnerQuotePage,
} from './PartnerPages';
import { useCommerce, useOnline } from './session';
import './commerce.css';

function Trips(props: PortalPageProps) {
  const search = new URL(props.href, location.origin).searchParams;
  const partner = search.get('partner');
  if (isId(partner)) return <PartnerOrderPage id={partner} search={search} />;
  if (partner === 'all') return <PartnerHistoryPage />;
  return (
    <>
      <a className="partner-history" href="/trips?partner=all">
        View partner stays
      </a>
      <PortalTrips {...props} />
    </>
  );
}

function SignInFirst() {
  return (
    <section className="rs-stay purchase-page">
      <h1>Checkout</h1>
      <p>Sign in to continue.</p>
      <a
        className="rs-button rs-button--primary"
        href={
          '/sign-in?returnTo=' +
          encodeURIComponent(location.pathname + location.search)
        }
      >
        Sign in
      </a>
    </section>
  );
}

function Checkout({ href }: PortalPageProps) {
  const commerce = useCommerce();
  const login = useLogin();
  if (!commerce || !login) return <SignInFirst />;
  const url = new URL(href, location.origin);
  if (url.searchParams.get('partner') === 'hanoi')
    return <PartnerQuotePage search={url.searchParams} />;
  const id = url.searchParams.get('reconcile');
  if (isId(id))
    return <PaymentRecovery key={id} bookingId={id} service={login.bookings} />;
  return <CheckoutPage key={href} href={href} customer={commerce.customerId} />;
}

function Premium(props: PortalPageProps) {
  return useCommerce() ? <PremiumPage {...props} /> : <SignInFirst />;
}

const commercePages: PortalPages = {
  checkout: Checkout,
  trips: Trips,
  premium: Premium,
};

function DemoBanner() {
  const online = useOnline();
  return (
    <div className="commerce-demo">
      <span>Local demo · No real charges</span>
      <a href="/checkout?partner=hanoi">Hanoi partner stay</a>
      <a href="/account/premium">Premium</a>
      {!online && (
        <strong role="status">Offline · Reconnect to update your stay.</strong>
      )}
    </div>
  );
}

/** The shared portal with Identity sign-in, plus the Commerce pages of the local demo. */
export function CommercePortal({ pages }: { pages?: PortalPages }) {
  return (
    <>
      <DemoBanner />
      <TripActions.Provider value={OrderActions}>
        <PortalRoot pages={{ ...pages, ...commercePages }} />
      </TripActions.Provider>
      <div id="demo-outcomes" />
    </>
  );
}
