import { useMembershipTime } from '../features/premium/useMembershipTime';
import {
  SuggestionHistory,
  type SuggestionSource,
} from '../features/event-suggestions/SuggestionHistory';
import { createContext, useContext } from 'react';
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
import { TripsProvider } from '../features/trips/pages/TripsProvider';
import {
  TripsListRoute,
  TripsOrderRoute,
} from '../features/trips/pages/TripsRoutes';
import type { BookingService } from '../features/trips/services/bookingService';
import { App, type PortalPageProps, type PortalPages } from './App';
import { followPortalLink } from './navigation';
import type { PortalSession } from './routes';

// A verified login supplies its own transport and current inbox snapshot.
type Login = Extract<PortalSession, { status: 'signed-in' }> & {
  sessionKey: string;
  bookings: BookingService;
  suggestions?: readonly InboxNotification[];
  suggestionSource?: SuggestionSource;
  premiumUntil?: string | null;
};
type Session = Exclude<PortalSession, { status: 'signed-in' }> | Login;
const LoginContext = createContext<Login | null>(null);

function Trips(props: PortalPageProps) {
  const login = useContext(LoginContext);
  return (
    login && (
      <TripsListRoute
        {...props}
        service={login.bookings}
        sessionKey={login.sessionKey}
      />
    )
  );
}

function Order(props: PortalPageProps) {
  const login = useContext(LoginContext);
  return (
    login && (
      <TripsOrderRoute
        {...props}
        service={login.bookings}
        sessionKey={login.sessionKey}
      />
    )
  );
}

function Inbox() {
  const login = useContext(LoginContext);
  return (
    <div className="rs-stay">
      <div className="rs-stay-heading">
        <h1>Inbox</h1>
      </div>
      {!login?.premium ? (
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
      ) : login.suggestionSource ? (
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
    </div>
  );
}

const pages: PortalPages = {
  home: DiscoveryHome,
  search: DiscoverySearch,
  providerRooms: ProviderRoomsPage,
  room: RoomDetailsPage,
  trips: Trips,
  order: Order,
  inbox: Inbox,
};

export function CustomerPortal({
  session = { status: 'signed-out' },
  retrySession,
}: {
  session?: Session;
  retrySession?: () => void;
}) {
  if (session.status !== 'signed-in') {
    return <App pages={pages} session={session} retrySession={retrySession} />;
  }
  // A new login or entitlement needs a fresh clock before any child loads data.
  return (
    <SignedInPortal
      key={JSON.stringify([session.sessionKey, session.premiumUntil])}
      session={session}
      retrySession={retrySession}
    />
  );
}

function SignedInPortal({
  session,
  retrySession,
}: {
  session: Login;
  retrySession?: () => void;
}) {
  const end = Date.parse(session.premiumUntil ?? '');
  const now = useMembershipTime(end);
  // The browser can remove access, never grant it.
  if (session.premium && session.premiumUntil !== undefined && !(now < end)) {
    session = { ...session, premium: false };
  }
  const portal = (
    <App pages={pages} session={session} retrySession={retrySession} />
  );
  return (
    <LoginContext.Provider value={session}>
      <TripsProvider service={session.bookings} sessionKey={session.sessionKey}>
        {portal}
      </TripsProvider>
    </LoginContext.Provider>
  );
}
