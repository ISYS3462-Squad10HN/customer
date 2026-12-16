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
import { ActivatePage } from '../features/registration/ActivatePage';
import { RegisterPage } from '../features/registration/RegisterPage';
import { SignInPage } from '../features/sign-in/SignInPage';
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
export type Login = Extract<PortalSession, { status: 'signed-in' }> & {
  sessionKey: string;
  bookings: BookingService;
  suggestions?: readonly InboxNotification[];
};
export type Session = Exclude<PortalSession, { status: 'signed-in' }> | Login;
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
        <p>
          Event suggestions are available with{' '}
          <a
            href="/account/premium"
            onClick={(event) => followPortalLink(event, '/account/premium')}
          >
            Premium membership
          </a>
          .
        </p>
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
  register: RegisterPage,
  activate: ActivatePage,
  signIn: SignInPage,
};

export function CustomerPortal({
  session = { status: 'signed-out' },
  retrySession,
}: {
  session?: Session;
  retrySession?: () => void;
}) {
  const portal = (
    <App pages={pages} session={session} retrySession={retrySession} />
  );
  if (session.status !== 'signed-in') return portal;
  return (
    <LoginContext.Provider key={session.sessionKey} value={session}>
      <TripsProvider service={session.bookings} sessionKey={session.sessionKey}>
        {portal}
      </TripsProvider>
    </LoginContext.Provider>
  );
}
