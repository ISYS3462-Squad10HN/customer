import { clearBadges } from '../shared/headless/navBadges';
import { ErrorState, LoadingState } from '../shared/ui/StateView';
import { EventRoute } from '../features/regional-events/EventRoutes';
import type { ApiRequest } from '../shared/http';
import { HostedMembership } from '../features/premium/HostedMembership';
import { PremiumPage } from '../features/commerce/PremiumPage';
import {
  PaymentOptionsStatus,
  usePaymentConfig,
} from '../features/commerce/CardForm';
import { PremiumMembership } from '../features/premium/PremiumMembership';
import { membershipView } from '../features/premium/membership';
import type { useMembership } from '../features/premium/useMembership';
import { useMembershipTime } from '../features/premium/useMembershipTime';
import {
  SuggestionHistory,
  type SuggestionSource,
} from '../features/event-suggestions/SuggestionHistory';
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { ProviderRoomsPage } from '../features/discovery/ProviderRoomsPage';
import { RoomDetailsPage } from '../features/discovery/RoomDetailsPage';
import {
  DiscoveryHome,
  DiscoverySearch,
} from '../features/discovery/SearchPages';
import {
  EventSuggestionInbox,
  type InboxNotification,
} from '../features/event-suggestions/EventSuggestionInbox';
import { ForgotPasswordPage } from '../features/password-reset/ForgotPasswordPage';
import { ResetPasswordPage } from '../features/password-reset/ResetPasswordPage';
import { passwordResetEnabled } from '../features/password-reset/availability';
import { ActivatePage } from '../features/registration/ActivatePage';
import { ProfilePage } from '../features/profile/ProfilePage';
import { CompleteSignInPage } from '../features/sso/CompleteSignInPage';
import { AuthRoute } from './AuthRoute';
import {
  TripsProvider,
  useTripsMemory,
} from '../features/trips/pages/TripsProvider';
import { bookingGroups } from '../features/trips/model/booking.types';
import { TripCancellationContext } from '../features/trips/components/TripCancellation';
import type { Booking } from '../features/trips/model/booking.types';
import { BookingReadError } from '../features/trips/services/bookingService';
import { ReviewEntryLink } from '../features/reviews/components';
import { reviewPages } from '../features/reviews/pages';
import { ReviewsProvider, useReviewRead } from '../features/reviews/runtime';
import type {
  EligibilitySource,
  ReviewService,
} from '../features/reviews/service';
import {
  TripsListRoute,
  TripsOrderRoute,
} from '../features/trips/pages/TripsRoutes';
import type { BookingService } from '../features/trips/services/bookingService';
import {
  App,
  type PortalPageProps,
  type PortalPages,
  type SignOutRequest,
} from './App';
import { followPortalLink } from './navigation';
import type { PortalSession } from './routes';

// A verified login supplies its own transport and current inbox snapshot.
export type Login = Extract<PortalSession, { status: 'signed-in' }> & {
  sessionKey: string;
  request?: ApiRequest;
  customerId?: string;
  /** False once another session has replaced this one. */
  isCurrent?: () => boolean;
  bookings: BookingService;
  suggestions?: readonly InboxNotification[];
  suggestionSource?: SuggestionSource;
  inboxSource?: SuggestionSource;
  premiumUntil?: string | null;
  membership?: ReturnType<typeof useMembership>;
  reviews?: { service: ReviewService; eligibility: EligibilitySource };
};
export type Session = Exclude<PortalSession, { status: 'signed-in' }> | Login;
const LoginContext = createContext<(Login & { reviewRevision: number }) | null>(
  null,
);
/** The signed-in customer's portal state, for pages a feature adds to the shell. */
export function useLogin() {
  return useContext(LoginContext);
}

export function Trips(props: PortalPageProps) {
  const login = useContext(LoginContext);
  return (
    login && (
      <TripsListRoute
        key={login.reviewRevision}
        {...props}
        service={login.bookings}
        sessionKey={login.sessionKey}
        subscribe={login.inboxSource?.subscribe}
        isCurrent={login.isCurrent}
      />
    )
  );
}

function Order(props: PortalPageProps) {
  const login = useContext(LoginContext);
  return login && <SignedInOrder login={login} {...props} />;
}

function SignedInOrder({
  login,
  ...props
}: PortalPageProps & { login: Login & { reviewRevision: number } }) {
  const memory = useTripsMemory(login.bookings, login.sessionKey);
  const invalidateTrips = useCallback(() => {
    bookingGroups.forEach((group) => memory?.forget(group));
  }, [memory]);
  const cancellation =
    login.request && login.customerId && login.isCurrent
      ? {
          request: login.request,
          customerId: login.customerId,
          isCurrent: login.isCurrent,
          subscribe: login.inboxSource?.subscribe,
          invalidateTrips,
        }
      : null;
  return (
    <TripCancellationContext.Provider value={cancellation}>
      <TripsOrderRoute
        reviewRevision={login.reviewRevision}
        {...props}
        service={login.bookings}
        sessionKey={login.sessionKey}
        renderReviewEntry={
          login.reviews
            ? (booking) => <OrderReviewEntry booking={booking} />
            : undefined
        }
      />
    </TripCancellationContext.Provider>
  );
}

function OrderReviewEntry({ booking }: { booking: Booking }) {
  const login = useContext(LoginContext)!;
  const eligibility = login.reviews!.eligibility;
  const load = useCallback(
    (signal: AbortSignal) =>
      booking.reviewId
        ? Promise.resolve('eligible' as const)
        : eligibility(booking.bookingId, signal),
    [eligibility, booking.bookingId, booking.reviewId],
  );
  const result = useReviewRead(load);
  if (result.loading) return <p role="status">Checking review eligibility…</p>;
  return (
    <ReviewEntryLink
      bookingId={booking.bookingId}
      reviewId={booking.reviewId}
      eligibility={
        result.error
          ? 'unavailable'
          : result.value === 'check-on-publish' &&
              booking.status !== 'CONFIRMED' &&
              booking.status !== 'CANCELLATION_REQUESTED'
            ? 'ineligible'
            : result.value!
      }
    />
  );
}

function MembershipPage(page: Partial<PortalPageProps> = {}) {
  const login = useContext(LoginContext);
  const membership = login?.membership;
  const refresh = membership?.refresh;
  const legacyOrigin = import.meta.env.VITE_PREMIUM_SANDBOX_ORIGIN;
  const legacyHosted =
    typeof legacyOrigin === 'string' &&
    /^https:\/\/[^/]+$/.test(legacyOrigin) &&
    legacyOrigin !== location.origin;
  const normalCheckoutEligible = Boolean(
    page?.href &&
    login?.request &&
    login.customerId &&
    !legacyHosted &&
    location.protocol === 'https:' &&
    navigator.locks,
  );
  const cardConfig = usePaymentConfig(false, normalCheckoutEligible, true);
  const verifiedMembership =
    membership?.account.status === 'ready'
      ? membership.account.membership
      : undefined;
  const membershipTime = useMembershipTime(
    Date.parse(verifiedMembership?.validUntil ?? ''),
    Date.parse(verifiedMembership?.startedAt ?? ''),
  );
  const standard =
    verifiedMembership &&
    membershipView(verifiedMembership, membershipTime)?.tier === 'Standard';
  useEffect(() => {
    if (!refresh) return;
    // A checkout on another device produces no local storage event. Re-read
    // Commerce on return without submitting or recovering a payment.
    let hidden = document.visibilityState === 'hidden';
    let cached = false;
    function leaving(event: PageTransitionEvent) {
      cached = event.persisted;
    }
    function visibilityChanged() {
      if (document.visibilityState === 'hidden') {
        hidden = true;
      } else if (hidden && !cached) {
        hidden = false;
        refresh?.();
      }
    }
    function restored(event: PageTransitionEvent) {
      if (!event.persisted) return;
      cached = false;
      hidden = true;
      visibilityChanged();
    }
    document.addEventListener('visibilitychange', visibilityChanged);
    window.addEventListener('pagehide', leaving);
    window.addEventListener('pageshow', restored);
    return () => {
      document.removeEventListener('visibilitychange', visibilityChanged);
      window.removeEventListener('pagehide', leaving);
      window.removeEventListener('pageshow', restored);
    };
  }, [refresh]);
  if (!membership) return <p role="status">Membership is unavailable.</p>;
  const origin = cardConfig.premiumCheckoutOrigin;
  const approvedOrigin =
    !cardConfig.failed && cardConfig.key && origin === location.origin
      ? origin
      : undefined;
  // An older card attempt may need read/verify recovery even when its config is no longer usable.
  // Merely having a key is not admission and never grants a payment form.
  let recovering = false;
  if (!legacyHosted && login.customerId && page.href) {
    try {
      recovering = Boolean(
        localStorage.getItem('roomscanner:premium:' + login.customerId),
      );
    } catch {
      /* Unreadable storage cannot authorize action. */
    }
  }
  if (
    page.href &&
    page.navigate &&
    login.request &&
    login.customerId &&
    navigator.locks &&
    !legacyHosted &&
    location.protocol === 'https:' &&
    (approvedOrigin || recovering)
  )
    return (
      <PremiumPage
        key={login.sessionKey + ':' + (approvedOrigin ?? 'recovery')}
        href={page.href}
        navigate={page.navigate}
        requestFocus={page.requestFocus}
        demo={false}
        origin={approvedOrigin}
        config={cardConfig}
      />
    );
  if (login.request && login.customerId && legacyHosted && navigator.locks)
    return (
      <HostedMembership
        key={login.sessionKey}
        customerId={login.customerId}
        request={login.request}
        membership={membership}
        origin={legacyOrigin}
      />
    );
  return (
    <>
      <PremiumMembership
        account={membership.account}
        checkout="idle"
        onRefreshMembership={membership.refresh}
      />
      {normalCheckoutEligible && standard && (
        <PaymentOptionsStatus config={cardConfig} />
      )}
    </>
  );
}

function Profile() {
  const login = useContext(LoginContext);
  if (!login?.request || !login.customerId || !login.isCurrent)
    return <p role="status">Your profile is currently unavailable.</p>;
  return (
    <ProfilePage
      key={login.sessionKey}
      request={login.request}
      owner={{ customerId: login.customerId, isCurrent: login.isCurrent }}
      membership={
        login.membershipCheck ?? (login.premium ? 'premium' : 'standard')
      }
    />
  );
}

function Inbox() {
  const login = useContext(LoginContext);
  return (
    <div className="rs-stay inbox">
      <div className="rs-stay-heading">
        <h1>Inbox</h1>
      </div>
      {login?.membershipCheck === 'loading' ? (
        <LoadingState label="Checking membership…" rows={1} />
      ) : login?.membershipCheck === 'unavailable' ? (
        <ErrorState
          title="We couldn’t load your membership."
          action={
            <button
              type="button"
              className="rs-button"
              onClick={login.membership?.refresh}
            >
              Check membership status
            </button>
          }
        />
      ) : !login?.premium ? (
        <p role="status">
          {!login?.admin && 'Standard membership. '}Event suggestions are
          available with{' '}
          <a
            href="/account/premium"
            onClick={(event) => followPortalLink(event, '/account/premium')}
          >
            Premium membership
          </a>
          .
        </p>
      ) : login.inboxSource ? null : login.suggestionSource ? (
        <SuggestionHistory
          onSearch={followPortalLink}
          source={login.suggestionSource}
        />
      ) : login.suggestions === undefined ? (
        <p role="status">Event suggestions are currently unavailable.</p>
      ) : (
        <EventSuggestionInbox
          notifications={login.suggestions}
          onSearch={followPortalLink}
        />
      )}
      {login?.inboxSource && !login.admin && (
        <SuggestionHistory
          key={login.sessionKey + String(login.premium)}
          source={login.inboxSource}
          onSearch={followPortalLink}
          premium={login.premium && !login.membershipCheck}
        />
      )}
    </div>
  );
}

function RegionalEvents({ href, requestFocus }: PortalPageProps) {
  const login = useContext(LoginContext);
  if (!login?.request)
    return <p role="status">Events are currently unavailable.</p>;
  if (login.membershipCheck && !login.admin) return <MembershipPage />;
  const path = href.split(/[?#]/)[0]!.replace(/\/$/, '');
  const premium = !path.startsWith('/admin/') && login.premium;
  return (
    <EventRoute
      key={[path, login.sessionKey, login.admin, premium].join(':')}
      path={path}
      request={login.request}
      premium={premium}
      admin={login.admin}
      requestFocus={requestFocus}
    />
  );
}

const basePages: PortalPages = {
  events: RegionalEvents,
  favourites: RegionalEvents,
  event: RegionalEvents,
  adminEvents: RegionalEvents,
  newEvent: RegionalEvents,
  editEvent: RegionalEvents,
  home: DiscoveryHome,
  search: DiscoverySearch,
  providerRooms: ProviderRoomsPage,
  room: RoomDetailsPage,
  trips: Trips,
  order: Order,
  inbox: Inbox,
  premium: MembershipPage,
  profile: Profile,
  // One component for both addresses keeps the card mounted between them.
  register: AuthRoute,
  activate: ActivatePage,
  signIn: AuthRoute,
  completeSignIn: CompleteSignInPage,
};

/** The reset pages join only when the build enables them; see `passwordResetEnabled`. */
export function availablePages(
  resetEnabled = passwordResetEnabled(),
): PortalPages {
  return resetEnabled
    ? {
        ...basePages,
        forgotPassword: ForgotPasswordPage,
        resetPassword: ResetPasswordPage,
      }
    : basePages;
}

const pages = availablePages();

export function CustomerPortal({
  session = { status: 'signed-out' },
  retrySession,
  signOut,
  onUnauthorized,
  pages: extensions,
}: {
  session?: Session;
  retrySession?: () => void;
  signOut?: SignOutRequest;
  onUnauthorized?: () => void;
  pages?: PortalPages;
}) {
  if (session.status !== 'signed-in')
    return (
      <App
        pages={extensions ? { ...pages, ...extensions } : pages}
        session={session}
        retrySession={retrySession}
      />
    );
  return (
    <SignedInPortal
      key={session.sessionKey}
      login={session}
      retrySession={retrySession}
      signOut={signOut}
      onUnauthorized={onUnauthorized}
      extensions={extensions}
    />
  );
}

function SignedInPortal({
  login,
  retrySession,
  signOut,
  onUnauthorized,
  extensions,
}: {
  login: Login;
  retrySession?: () => void;
  signOut?: SignOutRequest;
  onUnauthorized?: () => void;
  extensions?: PortalPages;
}) {
  const [expired, setExpired] = useState(false);
  const alive = useRef(false);
  const refused = useRef(false);
  const notify = useRef(onUnauthorized);
  // Runs when this login ends: refusal, sign-out or replacement.
  useEffect(() => clearBadges, [expired]);
  const currentBookings = useRef(login.bookings);
  useLayoutEffect(() => {
    notify.current = onUnauthorized;
    currentBookings.current = login.bookings;
  }, [onUnauthorized, login.bookings]);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  const refuse = useCallback(() => {
    if (!alive.current || refused.current) return;
    refused.current = true;
    setExpired(true);
    try {
      notify.current?.();
    } catch {
      /* The local privacy boundary still closes. */
    }
  }, []);
  const bookings = useMemo<BookingService>(() => {
    const source = login.bookings;
    async function read<T>(signal: AbortSignal, operation: () => Promise<T>) {
      try {
        return await operation();
      } catch (error) {
        if (
          !signal.aborted &&
          currentBookings.current === source &&
          error instanceof BookingReadError &&
          error.kind === 'unauthorized'
        )
          refuse();
        throw error;
      }
    }
    return {
      list: (request) => read(request.signal, () => source.list(request)),
      detail: (id, signal) => read(signal, () => source.detail(id, signal)),
      ...(source.recent
        ? {
            recent: (signal: AbortSignal) =>
              read(signal, () => source.recent!(signal)),
          }
        : {}),
    };
  }, [login.bookings, refuse]);
  if (expired)
    return (
      <App
        pages={extensions ? { ...pages, ...extensions } : pages}
        session={{ status: 'signed-out' }}
        retrySession={retrySession}
      />
    );
  return (
    <TripsProvider service={bookings} sessionKey={login.sessionKey}>
      <ReviewPortal
        login={login}
        bookings={bookings}
        refuse={refuse}
        retrySession={retrySession}
        signOut={signOut}
        extensions={extensions}
      />
    </TripsProvider>
  );
}

const pagesWithReviews: PortalPages = { ...pages, ...reviewPages };
function ReviewPortal({
  login,
  bookings,
  refuse,
  retrySession,
  signOut,
  extensions,
}: {
  login: Login;
  bookings: BookingService;
  refuse: () => void;
  retrySession?: () => void;
  signOut?: SignOutRequest;
  extensions?: PortalPages;
}) {
  const end = Date.parse(login.premiumUntil ?? '');
  const now = useMembershipTime(end);
  if (login.premium && login.premiumUntil !== undefined && !(now < end)) {
    login = { ...login, premium: false };
  }
  const memory = useTripsMemory(bookings, login.sessionKey);
  const [reviewRevision, refreshTrips] = useState(0);
  const focus = useRef<{ target: HTMLElement; path: string } | null>(null);
  const changed = useCallback(() => {
    bookingGroups.forEach((group) => memory?.forget(group));
    const path = location.pathname;
    if (path === '/trips') memory?.forgetOpener();
    if (
      /^\/trips(?:\/[^/]+)?$/.test(path) &&
      document.activeElement instanceof HTMLElement
    )
      focus.current = { target: document.activeElement, path };
    refreshTrips((value) => value + 1);
  }, [memory]);
  useEffect(() => {
    const before = focus.current;
    focus.current = null;
    if (!before || before.path !== location.pathname) return;
    (before.target.isConnected
      ? before.target
      : document
          .getElementById('portal-content')
          ?.querySelector<HTMLElement>('h1')
    )?.focus();
  }, [reviewRevision]);
  const routePages = login.reviews ? pagesWithReviews : pages;
  const portal = (
    <LoginContext.Provider value={{ ...login, bookings, reviewRevision }}>
      <App
        pages={extensions ? { ...routePages, ...extensions } : routePages}
        session={login}
        retrySession={retrySession}
        signOut={signOut}
      />
    </LoginContext.Provider>
  );
  return login.reviews ? (
    <ReviewsProvider
      service={login.reviews.service}
      eligibility={login.reviews.eligibility}
      sessionKey={login.sessionKey}
      onUnauthorized={refuse}
      onReviewChanged={changed}
    >
      {portal}
    </ReviewsProvider>
  ) : (
    portal
  );
}
