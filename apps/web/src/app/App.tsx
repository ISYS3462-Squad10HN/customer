import { WebReleases, webLabel } from './WebReleases';
import {
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import type { ComponentType, ReactNode, Ref } from 'react';
import {
  browserHref,
  followPortalLink,
  navigate,
  skipToContent,
  subscribeToNavigation,
} from './navigation';
import { forgetDestination } from './returnDestination';
import {
  afterSignIn,
  authSwitchHref,
  matchPortalRoute,
  openHref,
  primaryNavigation,
  readPortalUrl,
  routeAccess,
  signInHref,
} from './routes';
import type { PortalRoute, PortalSession, RouteId } from './routes';
import { waitMessage } from '../shared/http';
import type { Limited } from '../shared/http';
import { FooterCoast } from '../shared/ui/FooterCoast';
import { TravelIcon } from '../shared/ui/TravelGraphics';
import type { TravelSymbol } from '../shared/ui/TravelGraphics';
import { badgeCount, subscribeBadges } from '../shared/headless/navBadges';
import { PrivacyPolicy } from './PrivacyPolicy';
import { TermsOfService } from './TermsOfService';
import './portal-notice.css';

const guest: PortalSession = { status: 'signed-out' };

export type SignOutRequest = () => Promise<boolean | Limited>;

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
  /** Resolves to true only when the server confirmed the sign-out. */
  signOut?: SignOutRequest;
};
type PageFocus = { requestFocus?: PortalPageProps['requestFocus'] };

function PortalLink({
  href,
  label,
  className,
  children,
}: {
  href: string;
  label?: string;
  className?: string;
  children: ReactNode;
}) {
  return (
    <a
      href={href}
      aria-label={label}
      className={className}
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
        <img src="/brand/wordmark-light.svg" width="214" height="40" alt="" />
        <span>RoomScanner</span>
      </PortalLink>
    </div>
  );
}

function SignOut({ signOut }: { signOut: SignOutRequest }) {
  const [state, setState] = useState<'idle' | 'pending' | 'failed' | Limited>(
    'idle',
  );
  const failed = state === 'failed' || typeof state === 'object';
  return (
    <>
      <button
        className="rs-button rs-button--primary portal-account__sign-out"
        type="button"
        // Stays focusable, so a failure is announced next to the focused control.
        aria-disabled={state === 'pending'}
        onClick={async () => {
          if (state === 'pending') return;
          setState('pending');
          const result = await signOut();
          if (result !== true) setState(result || 'failed');
        }}
      >
        <TravelIcon name="signOut" />
        {state === 'pending' ? 'Signing out…' : 'Sign out'}
      </button>
      {failed && (
        <p role="alert">
          We could not confirm whether you signed out.{' '}
          {typeof state === 'object'
            ? waitMessage(state.retryAfter)
            : 'Try again.'}
        </p>
      )}
    </>
  );
}

function AccountActionGroup({
  title,
  description,
  children,
}: {
  title: string;
  description: string;
  children: ReactNode;
}) {
  const heading = useId();
  return (
    <section className="portal-account-group" aria-labelledby={heading}>
      <div>
        <h2 id={heading}>{title}</h2>
        <p>{description}</p>
      </div>
      <div className="portal-account-group__actions">{children}</div>
    </section>
  );
}

function AccountLinks({
  admin,
  signOut,
}: {
  admin: boolean;
  signOut?: SignOutRequest;
}) {
  return (
    <section className="portal-page portal-account">
      <div className="portal-account__header">
        <h1>Account</h1>
        {signOut && <SignOut signOut={signOut} />}
      </div>
      <div className="portal-account__groups">
        <AccountActionGroup
          title="Membership"
          description="View your plan and Premium benefits."
        >
          <PortalLink href="/account/premium" className="rs-button">
            Premium membership
          </PortalLink>
        </AccountActionGroup>
        <AccountActionGroup
          title="Profile"
          description="View or edit your details."
        >
          <PortalLink href="/account/profile" className="rs-button">
            Profile
          </PortalLink>
        </AccountActionGroup>
        <AccountActionGroup
          title="Reviews"
          description="Find reviews you have written for past stays."
        >
          <PortalLink href="/account/reviews" className="rs-button">
            My reviews
          </PortalLink>
        </AccountActionGroup>
        {admin && (
          <AccountActionGroup
            title="Administration"
            description="Manage the events shown in the portal."
          >
            <PortalLink href="/admin/events" className="rs-button">
              Manage regional events
            </PortalLink>
          </AccountActionGroup>
        )}
      </div>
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
  signOut,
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
  if (access === 'membership-check') {
    const Membership = pages?.premium;
    return Membership ? (
      <PortalNotice title={route.title}>
        <Membership
          href={href}
          navigate={navigate}
          requestFocus={requestFocus}
        />
      </PortalNotice>
    ) : (
      <PortalNotice title={route.title}>
        <p role="status">Membership could not be verified.</p>
      </PortalNotice>
    );
  }
  if (access === 'signed-out') {
    // App opens the sign-in form instead, so only a layout used on its own shows this link.
    return (
      <PortalNotice title={route.title}>
        <p>
          <PortalLink href={signInHref(href)}>Sign in</PortalLink> to continue.
        </p>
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
          Your session could not be checked.{' '}
          {session.status !== 'signed-in' && session.retryAfter ? (
            <>{waitMessage(session.retryAfter)} You can also </>
          ) : (
            'Try again or '
          )}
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
  if (route.id === 'premium' && Page)
    return (
      <PortalNotice title={route.title}>
        <Page href={href} navigate={navigate} requestFocus={requestFocus} />
      </PortalNotice>
    );
  if (route.id === 'releases') return <WebReleases />;
  if (route.id === 'privacy') return <PrivacyPolicy />;
  if (route.id === 'terms') return <TermsOfService />;
  if (Page)
    return <Page href={href} navigate={navigate} requestFocus={requestFocus} />;
  if (route.id === 'account' && session.status === 'signed-in') {
    return <AccountLinks admin={session.admin} signOut={signOut} />;
  }
  if (route.id === 'home') {
    return (
      <PortalNotice title="Customer Portal">
        <p>Find your next stay.</p>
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

const copyrightYear = new Date().getFullYear();
const footerGroups = [
  [
    'Explore',
    [
      ['Search', '/search'],
      ['Events', '/events'],
      ['Favourites', '/events/favourites'],
    ],
  ],
  [
    'Your trips',
    [
      ['Trips', '/trips'],
      ['Inbox', '/inbox'],
      ['My reviews', '/account/reviews'],
    ],
  ],
  [
    'Account',
    [
      ['Account', '/account'],
      ['Profile', '/account/profile'],
      ['Premium membership', '/account/premium'],
    ],
  ],
] as const;

function PortalFooter({
  pathname,
  route,
  signedIn,
  href: address,
}: {
  pathname?: string;
  route?: PortalRoute;
  signedIn: boolean;
  href: string;
}) {
  const current = footerGroups.some(([, links]) =>
    links.some(([, href]) => href === pathname),
  )
    ? undefined
    : primaryNavigation.find((item) => item.id === route?.section)?.href;
  function link(label: string, href: string) {
    const destination =
      href === '/sign-in' || href === '/register'
        ? authSwitchHref(href, address)
        : href;
    return (
      <a
        href={destination}
        aria-current={
          pathname === href ? 'page' : current === href ? 'location' : undefined
        }
        onClick={(event) => followPortalLink(event, destination)}
      >
        {label}
      </a>
    );
  }
  return (
    <footer className="portal-footer rs-stay">
      <nav className="portal-bar" aria-label="Footer">
        <div className="portal-footer__intro">
          <PortalBrand />
          <FooterCoast />
        </div>
        {(signedIn
          ? footerGroups
          : ([
              ['Explore', [['Search', '/search']]],
              [
                'Account',
                [
                  ['Sign in', '/sign-in'],
                  ['Sign up', '/register'],
                ],
              ],
            ] as const)
        ).map(([heading, links]) => (
          <div
            key={heading}
            className={
              heading === 'Account' ? 'portal-footer__account' : undefined
            }
          >
            <h2>{heading}</h2>
            <ul>
              {links.map(([label, href]) => (
                <li key={href}>{link(label, href)}</li>
              ))}
            </ul>
          </div>
        ))}
        <div className="portal-footer__legal">
          <span>© {copyrightYear} RoomScanner</span>
          <div className="portal-footer__version">
            <span>{webLabel()}</span>
            {link('Release history', '/releases')}
          </div>
          <div className="portal-footer__policy-links">
            {link('Privacy Policy', '/privacy')}
            {link('Terms of Service', '/terms')}
          </div>
        </div>
      </nav>
    </footer>
  );
}

// Where added stays and favourites land; Favourites live under Events.
const flyTargets: Partial<Record<string, string>> = {
  trips: 'trips',
  events: 'favourites',
};

const navigationIcons = {
  search: 'compass',
  trips: 'luggage',
  events: 'ticket',
  inbox: 'inbox',
  account: 'account',
} satisfies Record<(typeof primaryNavigation)[number]['id'], TravelSymbol>;

const guestNavigation = [
  primaryNavigation[0],
  { id: 'signIn', label: 'Sign in', href: '/sign-in' },
  { id: 'register', label: 'Sign up', href: '/register' },
] as const;

function NavBadge({ id }: { id: string }) {
  const count = useSyncExternalStore(
    subscribeBadges,
    () => badgeCount(id),
    () => 0,
  );
  if (!count) return null;
  // A new key restarts the pop each time the count changes.
  return (
    <span key={count} className="portal-nav__badge rs-pop">
      <span aria-hidden="true">{count > 99 ? '99+' : count}</span>
      <span className="rs-visually-hidden">{count} new</span>
    </span>
  );
}

/** A badge on an earlier link can move the current destination without resizing it. */
function useNavIndicator(section: string | undefined, signedIn: boolean) {
  const list = useRef<HTMLUListElement>(null);
  useLayoutEffect(() => {
    const nav = list.current;
    const current = nav?.querySelector<HTMLElement>('[aria-current]');
    if (!nav) return;
    const measure = () => {
      nav.style.setProperty('--rs-tab-x', `${current?.offsetLeft ?? 0}px`);
      nav.style.setProperty('--rs-tab-w', `${current?.offsetWidth ?? 0}px`);
    };
    measure();
    if (!current || typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(measure);
    observer.observe(nav);
    nav.querySelectorAll('a').forEach((link) => observer.observe(link));
    return () => observer.disconnect();
  }, [section, signedIn]);
  return list;
}

export function PortalLayout({
  href,
  route,
  mainRef,
  session = guest,
  pages,
  retrySession,
  signOut,
  requestFocus,
}: AppProps &
  PageFocus & {
    href: string;
    route?: PortalRoute;
    mainRef?: Ref<HTMLElement>;
  }) {
  const pathname = readPortalUrl(href)?.pathname.replace(/\/$/, '');
  const signedIn = session.status === 'signed-in';
  const active =
    route?.id === 'signIn' || route?.id === 'register'
      ? route.id
      : route?.section;
  const navIndicator = useNavIndicator(active, signedIn);
  const destinations = (
    <ul
      className="portal-nav rs-tabs"
      data-guest={!signedIn}
      ref={navIndicator}
    >
      {(signedIn ? primaryNavigation : guestNavigation).map((item) => {
        const authAction = item.id === 'signIn' || item.id === 'register';
        const destination = authAction
          ? authSwitchHref(item.href, href)
          : item.href;
        const current = active === item.id;
        return (
          <li key={item.id}>
            <a
              href={destination}
              aria-current={
                current
                  ? pathname === item.href
                    ? 'page'
                    : 'location'
                  : undefined
              }
              className={
                item.id === 'register' ? 'portal-nav__signup' : undefined
              }
              data-fly-target={flyTargets[item.id]}
              onClick={(event) => followPortalLink(event, destination)}
            >
              {!authAction && <TravelIcon name={navigationIcons[item.id]} />}
              <span className="portal-nav__label">{item.label}</span>
              {signedIn && <NavBadge id={item.id} />}
            </a>
          </li>
        );
      })}
      <li className="rs-tabs__indicator" aria-hidden="true" />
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
          signOut={signOut}
          requestFocus={requestFocus}
        />
      </main>
      <PortalFooter
        pathname={pathname}
        route={route}
        signedIn={signedIn}
        href={href}
      />
    </div>
  );
}

export function App({
  pages,
  session = guest,
  retrySession,
  signOut,
}: AppProps = {}) {
  const address = useSyncExternalStore(
    subscribeToNavigation,
    browserHref,
    () => '/',
  );
  const href = openHref(address, session);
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
      if (route?.id === 'home') {
        main.current?.focus({ preventScroll: true });
        if (window.scrollY !== 0)
          window.scrollTo({ top: 0, behavior: 'instant' });
      } else {
        (requestedFocus.current?.isConnected
          ? requestedFocus.current
          : main.current
        )?.focus();
      }
      // A tall page can already intersect the viewport when opened from the footer or a long form.
      if (route?.id === 'releases' || route?.id === 'profile')
        main.current?.scrollIntoView?.({ block: 'start', behavior: 'instant' });
      previousPath.current = pathname;
    }
    requestedFocus.current = null;
  }, [pathname, route?.title, route?.id]);

  useEffect(() => {
    if (session.status === 'signed-in' && route?.id === 'signIn') {
      forgetDestination();
      navigate(afterSignIn(href, session), true);
    }
  }, [href, route?.id, session]);

  // The sign-in form takes over a protected address, so Back leaves the form.
  useLayoutEffect(() => {
    if (href !== address) navigate(href, true);
  }, [address, href]);

  return (
    <PortalLayout
      href={href}
      route={route}
      mainRef={main}
      pages={pages}
      session={session}
      retrySession={retrySession}
      signOut={signOut}
      requestFocus={requestFocus}
    />
  );
}
