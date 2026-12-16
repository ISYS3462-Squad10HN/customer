import { useCallback, useEffect, useRef, useSyncExternalStore } from 'react';
import type { ComponentType, ReactNode, Ref } from 'react';
import {
  browserHref,
  followPortalLink,
  navigate,
  skipToContent,
  subscribeToNavigation,
} from './navigation';
import {
  afterSignIn,
  matchPortalRoute,
  primaryNavigation,
  readPortalUrl,
  routeAccess,
  signInHref,
} from './routes';
import type { PortalRoute, PortalSession, RouteId } from './routes';
import './portal-notice.css';

const guest: PortalSession = { status: 'signed-out' };

export type PortalPageProps = {
  href: string;
  navigate: typeof navigate;
  // A page can restore a destination control; the shell otherwise focuses main.
  requestFocus?: (target: HTMLElement) => void;
};
export type PortalPages = Partial<
  Record<RouteId, ComponentType<PortalPageProps>>
>;

type AppProps = {
  pages?: PortalPages;
  session?: PortalSession;
  retrySession?: () => void;
};
type PageFocus = { requestFocus?: PortalPageProps['requestFocus'] };

function PortalLink({
  href,
  label,
  children,
}: {
  href: string;
  label?: string;
  children: ReactNode;
}) {
  return (
    <a
      href={href}
      aria-label={label}
      onClick={(event) => followPortalLink(event, href)}
    >
      {children}
    </a>
  );
}

function PortalBrand() {
  return (
    <div className="portal-brand">
      <PortalLink href="/" label="RoomScanner home">
        <span className="portal-brand__mark">
          <img
            src="/roomscanner-logo-transparent.png"
            width="76"
            height="76"
            alt=""
          />
        </span>
        RoomScanner
      </PortalLink>
    </div>
  );
}

function AccountLinks({ admin }: { admin: boolean }) {
  return (
    <section className="portal-page">
      <h1>Account</h1>
      <ul className="portal-account-links">
        <li>
          <PortalLink href="/account/profile">Profile</PortalLink>
        </li>
        <li>
          <PortalLink href="/account/premium">Premium membership</PortalLink>
        </li>
        <li>
          <PortalLink href="/account/reviews">My reviews</PortalLink>
        </li>
        {admin && (
          <li>
            <PortalLink href="/admin/events">Manage regional events</PortalLink>
          </li>
        )}
      </ul>
    </section>
  );
}

function PortalNotice({
  title,
  children,
}: {
  title: string;
  children: ReactNode;
}) {
  return (
    <section className="portal-page portal-notice rs-stay">
      <h1>{title}</h1>
      {children}
    </section>
  );
}

function RouteContent({
  route,
  href,
  pages,
  session,
  retrySession,
  requestFocus,
}: AppProps &
  PageFocus & { route?: PortalRoute; href: string; session: PortalSession }) {
  if (!route) {
    return (
      <PortalNotice title="Page not found">
        <p>
          Check the address or{' '}
          <PortalLink href="/search">go to Search</PortalLink>.
        </p>
      </PortalNotice>
    );
  }

  const access = routeAccess(route, session);
  if (access === 'signed-out') {
    return (
      <PortalNotice title={route.title}>
        <p>
          {route.id === 'trips'
            ? 'Sign in to view your bookings and payment status.'
            : route.id === 'inbox'
              ? 'Sign in to see your notifications.'
              : 'Sign in to continue.'}
        </p>
        <div className="portal-notice-actions">
          <PortalLink href={signInHref(href)}>Sign in</PortalLink>
          <PortalLink href="/search">Browse stays</PortalLink>
        </div>
      </PortalNotice>
    );
  }
  if (access === 'checking') {
    return (
      <PortalNotice title={route.title}>
        <p role="status">Checking your session…</p>
      </PortalNotice>
    );
  }
  if (access === 'unavailable') {
    return (
      <PortalNotice title={route.title}>
        <p role="status">
          Your session could not be checked. Try again or{' '}
          <PortalLink href="/search">go to Search</PortalLink>.
        </p>
        {retrySession && (
          <button className="rs-button" type="button" onClick={retrySession}>
            Retry session check
          </button>
        )}
      </PortalNotice>
    );
  }
  if (access === 'forbidden') {
    return (
      <PortalNotice title="Access denied">
        <p>
          This page requires an administrator account.{' '}
          <PortalLink href="/account">Go to Account</PortalLink>.
        </p>
      </PortalNotice>
    );
  }
  if (access === 'premium-required') {
    return (
      <PortalNotice title={route.title}>
        <p>
          This page requires active Premium.{' '}
          <PortalLink href="/account/premium">View membership</PortalLink>.
        </p>
      </PortalNotice>
    );
  }

  const Page = pages?.[route.id];
  if (Page)
    return <Page href={href} navigate={navigate} requestFocus={requestFocus} />;
  if (route.id === 'account' && session.status === 'signed-in') {
    return <AccountLinks admin={session.admin} />;
  }
  if (route.id === 'home') {
    return (
      <PortalNotice title="Customer Portal">
        <p>Accommodation search and booking for Japan and South Korea.</p>
      </PortalNotice>
    );
  }
  return (
    <PortalNotice title={route.title}>
      <p>
        This page is currently unavailable.{' '}
        <PortalLink href="/search">Browse stays</PortalLink>
      </p>
    </PortalNotice>
  );
}

export function PortalLayout({
  href,
  route,
  mainRef,
  session = guest,
  pages,
  retrySession,
  requestFocus,
}: AppProps &
  PageFocus & {
    href: string;
    route?: PortalRoute;
    mainRef?: Ref<HTMLElement>;
  }) {
  const pathname = readPortalUrl(href)?.pathname.replace(/\/$/, '');
  const destinations = (
    <ul className="portal-nav">
      {primaryNavigation.map((item) => {
        const current = route?.section === item.id;
        return (
          <li key={item.id}>
            <a
              href={item.href}
              aria-current={
                current
                  ? pathname === item.href
                    ? 'page'
                    : 'location'
                  : undefined
              }
              onClick={(event) => followPortalLink(event, item.href)}
            >
              {item.label}
            </a>
          </li>
        );
      })}
    </ul>
  );
  return (
    <div className="portal-shell">
      <a
        className="portal-skip-link"
        href="#portal-content"
        onClick={skipToContent}
      >
        Skip to main content
      </a>
      <header className="portal-header">
        <div className="portal-bar">
          <PortalBrand />
          <nav aria-label="Primary">{destinations}</nav>
        </div>
      </header>
      <main
        className="portal-main"
        id="portal-content"
        ref={mainRef}
        tabIndex={-1}
      >
        <RouteContent
          href={href}
          route={route}
          pages={pages}
          session={session}
          retrySession={retrySession}
          requestFocus={requestFocus}
        />
      </main>
      <footer className="portal-footer">
        <nav className="portal-bar" aria-label="Footer">
          <PortalBrand />
          {destinations}
        </nav>
      </footer>
    </div>
  );
}

export function App({ pages, session = guest, retrySession }: AppProps = {}) {
  const href = useSyncExternalStore(
    subscribeToNavigation,
    browserHref,
    () => '/',
  );
  const pathname = readPortalUrl(href)?.pathname ?? '/';
  const route = matchPortalRoute(pathname);
  const main = useRef<HTMLElement>(null);
  const previousPath = useRef(pathname);
  const requestedFocus = useRef<HTMLElement | null>(null);
  const requestFocus = useCallback((target: HTMLElement) => {
    if (target.isConnected) {
      requestedFocus.current = target;
      target.focus();
    }
  }, []);

  useEffect(() => {
    document.title = (route?.title ?? 'Page not found') + ' · RoomScanner';
    if (pathname !== previousPath.current) {
      (requestedFocus.current?.isConnected
        ? requestedFocus.current
        : main.current
      )?.focus();
      previousPath.current = pathname;
    }
    requestedFocus.current = null;
  }, [pathname, route?.title]);

  useEffect(() => {
    if (session.status === 'signed-in' && route?.id === 'signIn') {
      navigate(afterSignIn(href, session), true);
    }
  }, [href, route?.id, session]);

  return (
    <PortalLayout
      href={href}
      route={route}
      mainRef={main}
      pages={pages}
      session={session}
      retrySession={retrySession}
      requestFocus={requestFocus}
    />
  );
}
