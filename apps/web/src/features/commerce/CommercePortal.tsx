import { useCallback, useEffect, useRef, useState } from 'react';
import {
  session,
  useCommerce,
  useOnline,
  type Login,
  type Account,
} from './session';
import type { PortalPages, PortalPageProps } from '../../app/App';
import { CustomerPortal, Trips as PortalTrips } from '../../app/CustomerPortal';
import { navigate } from '../../app/navigation';
import { createBookingService } from '../trips/services/bookingService';
import { TripActions } from '../trips/components/TripDetails';
import { OrderActions } from './OrderActions';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { api, isId } from './commerceService';
import { CheckoutPage, PaymentRecovery } from './CheckoutPage';
import { PremiumPage } from './PremiumPage';
import { PartnerStay, PartnerHistory, PartnerOrder } from './PartnerStay';
import { useMembershipTime } from '../premium/useMembershipTime';
import './commerce.css';

const service = createBookingService((path, signal) =>
  fetch(path, {
    signal,
    cache: 'no-store',
    redirect: 'error',
    credentials: 'same-origin',
  }),
);

function Trips(props: PortalPageProps) {
  const partner = new URL(props.href, location.origin).searchParams.get(
    'partner',
  );
  if (isId(partner)) return <PartnerOrder key={partner} id={partner} />;
  if (partner === 'all') return <PartnerHistory />;
  return (
    <>
      <a className="partner-history" href="/trips?partner=all">
        View partner stays
      </a>
      <PortalTrips {...props} />
    </>
  );
}
function Checkout({ href }: PortalPageProps) {
  const login = useCommerce()!.login;
  if (new URL(href, location.origin).searchParams.get('partner') === 'hanoi')
    return <PartnerStay />;
  const id = new URL(href, location.origin).searchParams.get('reconcile');
  if (isId(id))
    return <PaymentRecovery key={id} bookingId={id} service={service} />;
  return <CheckoutPage key={href} href={href} customer={login.customerId!} />;
}

function DemoSignIn() {
  const { busy, error, switchAccount } = useCommerce()!;
  return (
    <section className="rs-stay purchase-page">
      <h1>Sign in to continue</h1>
      <p>Choose a local demo account. Your selected stay will follow you.</p>
      <div className="purchase-actions" aria-busy={busy}>
        <button
          className="rs-button rs-button--primary"
          disabled={busy}
          onClick={() => switchAccount('a')}
        >
          Sign in as guest A
        </button>
        <button
          className="rs-button"
          disabled={busy}
          onClick={() => switchAccount('b')}
        >
          Sign in as guest B
        </button>
      </div>
      {busy && <p role="status">Signing in…</p>}
      {error && <p role="alert">{error}</p>}
    </section>
  );
}
export function CommercePortal({ pages }: { pages?: PortalPages }) {
  const [login, setLogin] = useState<Login>();
  const online = useOnline();
  const { run, busy, error } = useAsyncAction();
  const refreshRequested = useRef(false);
  const refresh = useCallback(() => {
    // Coalesce focus, reconnect and verified activation while a lookup is running.
    refreshRequested.current = true;
    return run(async (signal) => {
      while (refreshRequested.current && !signal.aborted) {
        refreshRequested.current = false;
        try {
          const next = await api<Login>('demo/session', signal);
          if (!refreshRequested.current) setLogin(next);
        } catch (error) {
          if (refreshRequested.current) continue;
          if (!signal.aborted) setLogin(undefined);
          throw error;
        }
      }
    });
  }, [run]);
  useEffect(() => {
    void refresh();
    const changed = () => {
      void refresh();
    };
    window.addEventListener('focus', changed);
    window.addEventListener('online', changed);
    return () => {
      window.removeEventListener('focus', changed);
      window.removeEventListener('online', changed);
    };
  }, [refresh]);
  const switchAccount = (account: Account) => {
    void run(async (signal) => {
      const next = await api<Login>('demo/session', signal, { account });
      setLogin(next);
      if (!next.sessionKey) navigate('/');
    });
  };
  const premiumUntil = Date.parse(login?.premiumUntil ?? '');
  const now = useMembershipTime(premiumUntil);
  const access = login?.sessionKey
    ? {
        status: 'signed-in' as const,
        sessionKey: login.sessionKey,
        bookings: service,
        premium: now < premiumUntil,
        admin: false,
      }
    : login
      ? { status: 'signed-out' as const }
      : error
        ? { status: 'unavailable' as const }
        : { status: 'checking' as const };
  return (
    <session.Provider
      value={
        login
          ? { login, switchAccount, refreshSession: refresh, busy, error }
          : null
      }
    >
      <div className="commerce-demo">
        <span>Local demo · No real charges</span>
        <a href="/checkout?partner=hanoi">Hanoi partner stay</a>
        <a href="/account/premium">Premium</a>
        {login?.sessionKey ? (
          <>
            <span>{login.name}</span>
            <button
              type="button"
              disabled={busy || !online}
              onClick={() => switchAccount('logout')}
            >
              Sign out
            </button>
          </>
        ) : login ? (
          <a href="/sign-in">Sign in</a>
        ) : error ? (
          <button onClick={refresh}>Retry session</button>
        ) : null}
        {!online && (
          <strong role="status">
            Offline · Reconnect to update your stay.
          </strong>
        )}
        {error && login?.sessionKey && <span role="alert">{error}</span>}
      </div>
      <TripActions.Provider value={OrderActions}>
        <CustomerPortal
          pages={{
            ...pages,
            ...(login && {
              checkout: Checkout,
              trips: Trips,
              signIn: DemoSignIn,
              premium: PremiumPage,
            }),
          }}
          session={access}
          retrySession={refresh}
        />
      </TripActions.Provider>
      <div id="demo-outcomes" />
    </session.Provider>
  );
}
