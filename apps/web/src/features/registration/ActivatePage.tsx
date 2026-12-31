import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import type { ReactNode } from 'react';
import { rememberedSignIn } from '../../app/returnDestination';
import { signInDestination } from '../../app/routes';
import { createRegistrationApi } from './registrationApi';
import { createActivationFlow, createResendFlow } from './registrationFlow';
import type { ActivationFlow, ResendFlow } from './registrationFlow';
import { SignInLink } from './RegisterPage';
import { ResendActivation } from './ResendActivation';
import './registration.css';

/**
 * Emailed links are /activate#token=... and /reset-password#token=... . Browsers never send the part after # to a server, so
 * the token stays out of access logs and Referer headers.
 */
export function linkToken(href: string): string | null {
  const start = href.indexOf('#');
  if (start < 0) return null;
  return new URLSearchParams(href.slice(start + 1)).get('token') || null;
}

export function Result({
  title,
  children,
}: {
  title: string;
  children: ReactNode;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    heading.current?.focus();
  }, []);
  return (
    <section className="portal-page rs-stay auth registration-result">
      <h1 ref={heading} tabIndex={-1}>
        {title}
      </h1>
      {children}
    </section>
  );
}

/** The sign-in link of a finished email step, and the page it leads back to. */
export function NextSignIn({
  href,
  children,
}: {
  href: string;
  children?: ReactNode;
}) {
  const destination = signInDestination(href);
  return (
    <>
      <p>
        {children} You can now <SignInLink href={href}>sign in</SignInLink>
        {destination && (
          <>
            {' '}
            to open <strong>{destination}</strong>
          </>
        )}
        .
      </p>
      {!destination && (
        <p>
          Started on another device or in another browser? Sign in there to pick
          up where you left off.
        </p>
      )}
    </>
  );
}

export function ActivationView({
  flow,
  resend,
  signInHref = '/sign-in',
}: {
  flow: ActivationFlow;
  resend: ResendFlow;
  signInHref?: string;
}) {
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  if (state.status === 'activated') {
    return (
      <Result title="Account activated">
        <NextSignIn href={signInHref} />
      </Result>
    );
  }
  if (state.status === 'gone') {
    return (
      <Result title="Link no longer works">
        <p>
          This activation link has expired or was already used. If you already
          activated your account,{' '}
          <SignInLink href={signInHref}>sign in</SignInLink>.
        </p>
        <ResendActivation flow={resend} />
      </Result>
    );
  }
  if (state.status === 'malformed') {
    return (
      <Result title="Link not recognised">
        <p>
          This activation link is incomplete. Open the full link from your
          activation email, or ask for a new one.
        </p>
        <ResendActivation flow={resend} />
      </Result>
    );
  }
  const activating = state.status === 'activating';
  const message = state.status === 'ready' ? state.message : undefined;
  return (
    <section className="portal-page rs-stay auth registration-result">
      <h1>Activate account</h1>
      <p>Activate your account to start signing in.</p>
      {message && (
        <p className="rs-status rs-status--error" role="alert">
          {message}
        </p>
      )}
      {/* A link works once. Waiting for a click stops email scanners from using it up. */}
      <button
        className="rs-button rs-button--primary"
        type="button"
        aria-disabled={activating}
        onClick={() => void flow.activate()}
      >
        {activating ? 'Activating…' : 'Activate account'}
      </button>
      <p className="registration__live" role="status">
        {activating ? 'Activating your account.' : ''}
      </p>
    </section>
  );
}

const api = createRegistrationApi();

function Activation({ token }: { token: string | null }) {
  const [flow] = useState(() => createActivationFlow(api, token));
  const [resend] = useState(() => createResendFlow(api));
  const [signInHref] = useState(() => rememberedSignIn());
  return <ActivationView flow={flow} resend={resend} signInHref={signInHref} />;
}

export function ActivatePage({ href }: { href: string }) {
  const token = linkToken(href);
  // Opening a different link in the same tab starts a fresh activation.
  return <Activation key={token ?? ''} token={token} />;
}
