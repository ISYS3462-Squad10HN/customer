import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { navigate as portalNavigate } from '../../app/navigation';
import { afterSignIn, signInHref } from '../../app/routes';
import {
  AuthSwitch,
  CountryField,
  SignInLink,
  TextField,
  focusFirstError,
} from '../registration/RegisterPage';
import { DialCodeField } from '../registration/DialCodeField';
import { toDialCode } from '../registration/countries';
import { localToday, validateProfile } from '../registration/registrationRules';
import type { FieldErrors } from '../registration/registrationRules';
import '../registration/registration.css';
import { portalSession } from '../sign-in/session';
import type { SessionStore } from '../sign-in/session';
import { acrossTabs } from '../sign-in/sessionKeeper';
import type { SignedInSession } from '../sign-in/signInApi';
import { waitMessage } from '../../shared/http';
import type { Limited } from '../../shared/http';
import { GoogleSignIn, ssoReturnKey } from './GoogleSignIn';
import { googleSignInEnabled } from './availability';
import { createSsoApi } from './ssoApi';
import type { SsoApi, SsoProfile } from './ssoApi';

export type CompleteState =
  | { status: 'checking' | 'signed-in' }
  | {
      status:
        | 'cancelled'
        | 'failed'
        | 'expired'
        | 'denied'
        | 'email-taken'
        | 'unavailable'
        | 'unknown'
        | 'unconfirmed'
        | 'registered';
    }
  | (Limited & { status: 'limited' })
  | {
      status: 'details';
      token: string;
      errors: FieldErrors;
      message?: string;
      emailTaken?: boolean;
      submitting?: boolean;
    };

/** The code and state Google added to /sign-in/complete, or the error it sent instead. */
export function providerReply(href: string) {
  const query = new URL(href, 'https://roomscanner.invalid').searchParams;
  return {
    code: query.get('code') ?? '',
    state: query.get('state') ?? '',
    error: query.get('error'),
  };
}

/**
 * What the page shows first. Only access_denied means the customer said no; any other error is a
 * fault on Google's side or ours (RFC 6749, section 4.1.2.1). Neither has a code to redeem, so an
 * error never reaches Identity.
 */
export function firstState(
  reply: ReturnType<typeof providerReply>,
): CompleteState {
  if (reply.error !== null) {
    return { status: reply.error === 'access_denied' ? 'cancelled' : 'failed' };
  }
  return { status: reply.code && reply.state ? 'checking' : 'expired' };
}

function text(form: FormData, name: string) {
  const value = form.get(name);
  return typeof value === 'string' ? value : '';
}

export function readProfile(form: FormData): SsoProfile {
  return {
    phone: {
      dialCode: toDialCode(text(form, 'phone.dialCode')),
      number: text(form, 'phone.number').replace(/\s/g, ''),
    },
    countryOfResidence: text(form, 'countryOfResidence'),
    birthday: text(form, 'birthday'),
    passportNumber: text(form, 'passportNumber').trim() || null,
  };
}

/** The sign-in address that still leads back to the page the customer came from. */
function savedSignIn() {
  try {
    const returnTo = window.sessionStorage.getItem(ssoReturnKey);
    return returnTo ? signInHref(returnTo) : '/sign-in';
  } catch {
    return '/sign-in';
  }
}

function forgetReturn() {
  try {
    window.sessionStorage.removeItem(ssoReturnKey);
  } catch {
    // Storage may be blocked; then nothing was saved either.
  }
}

export function CompleteSignIn({
  href,
  api,
  session,
  navigate,
}: {
  href: string;
  api: SsoApi;
  session: Pick<SessionStore, 'signIn' | 'getSession' | 'getGeneration'>;
  navigate: (href: string, replace?: boolean) => void;
}) {
  const [reply] = useState(() => providerReply(href));
  const [state, setState] = useState<CompleteState>(() => {
    const first = firstState(reply);
    // An earlier session came back while Google's reply waited, so the shell opened this page again
    // without the reply. That customer is signed in and has nothing to start again.
    return first.status === 'expired' &&
      session.getSession().status === 'signed-in'
      ? { status: 'signed-in' }
      : first;
  });
  const [signIn] = useState(savedSignIn);
  const visit = useRef<AbortController>(undefined);
  const form = useRef<HTMLFormElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const shown = useRef<CompleteState['status']>(undefined);

  const leave = () => {
    forgetReturn();
    // Identity supplies the role. PortalRoot still has to check membership for this login.
    const login = session.getSession();
    const target = afterSignIn(
      signIn,
      login.status === 'signed-in'
        ? { ...login, membershipCheck: 'loading' }
        : login,
    );
    navigate(target, true);
  };
  const finish = (signedIn: SignedInSession) => {
    session.signIn(signedIn);
    setState({ status: 'signed-in' });
    leave();
  };

  /**
   * Sends one request for this visit. The answer is undefined when it no longer counts: the page was
   * left, or somebody signed in or out meanwhile and that session must not be replaced. No answer is
   * kept, so opening the page again always asks Identity.
   */
  async function ask<T>(send: (signal: AbortSignal) => Promise<T>) {
    const { signal } = visit.current!;
    const generation = session.getGeneration();
    const answer = await send(signal);
    if (signal.aborted) return undefined;
    if (session.getGeneration() === generation) return answer;
    setState({ status: 'expired' });
    return undefined;
  }

  async function redeem() {
    const outcome = await ask((signal) =>
      api.complete(reply.code, reply.state, signal),
    );
    if (!outcome) return;
    if (outcome.kind === 'signed-in') finish(outcome.session);
    else if (outcome.kind === 'registration')
      setState({
        status: 'details',
        token: outcome.registrationToken,
        errors: {},
      });
    else if (outcome.kind === 'limited')
      setState({ ...outcome, status: 'limited' });
    else setState({ status: outcome.kind });
  }

  useEffect(() => {
    // The code and state must not stay in the address bar or the history.
    window.history.replaceState(null, '', '/sign-in/complete');
    const current = new AbortController();
    visit.current = current;
    if (state.status === 'signed-in') leave();
    else if (state.status === 'checking') {
      // React runs this effect twice in development. The first visit has ended by this step, before
      // it sends anything, so the code is still redeemed once.
      void Promise.resolve().then(() => {
        if (!current.signal.aborted) void redeem();
      });
    }
    return () => current.abort();
    // Runs once for the reply this page opened with.
    // oxlint-disable-next-line react/exhaustive-deps
  }, []);

  useEffect(() => {
    const replaced = shown.current !== state.status;
    shown.current = state.status;
    // A new view replaces the one that had focus. Within the form, focus moves only to an error.
    if (replaced) heading.current?.focus();
    else if (state.status === 'details')
      focusFirstError(form.current, state.errors);
  }, [state]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (state.status !== 'details' || state.submitting) return;
    const profile = readProfile(new FormData(event.currentTarget));
    const errors = validateProfile(profile, localToday());
    if (Object.keys(errors).length) {
      setState({ ...state, errors, message: undefined, emailTaken: false });
      return;
    }
    setState({ ...state, errors: {}, submitting: true, message: undefined });
    const outcome = await ask((signal) =>
      api.register(state.token, profile, signal),
    );
    if (!outcome) return;
    switch (outcome.kind) {
      case 'signed-in':
        finish(outcome.session);
        return;
      case 'invalid':
        setState({ ...state, errors: outcome.errors, submitting: false });
        return;
      case 'phone-taken':
        setState({
          ...state,
          submitting: false,
          errors: {
            'phone.number':
              'This phone number already has an account. Use another number.',
          },
        });
        return;
      case 'email-taken':
        setState({ ...state, submitting: false, errors: {}, emailTaken: true });
        return;
      case 'account-exists':
        // For example, this form was already sent from another tab.
        setState({ status: 'registered' });
        return;
      case 'expired':
        setState({ status: 'expired' });
        return;
      case 'limited':
        setState({
          ...state,
          submitting: false,
          errors: {},
          message: waitMessage(outcome.retryAfter),
        });
        return;
      case 'unknown':
        // The form goes away, so it cannot be sent again. A new Google sign-in finds the account, or
        // asks for these details again if there is none.
        setState({ status: 'unconfirmed' });
        return;
      case 'unavailable':
        setState({
          ...state,
          submitting: false,
          errors: {},
          message:
            'We could not create your account right now. Try again shortly.',
        });
    }
  }

  if (state.status === 'checking' || state.status === 'signed-in') {
    return (
      <section className="portal-page rs-stay auth registration-result">
        <h1>Signing you in</h1>
        <p role="status">
          {state.status === 'checking'
            ? 'Checking your Google account…'
            : 'Taking you to your page…'}
        </p>
      </section>
    );
  }

  if (state.status === 'limited') {
    return (
      <section className="portal-page rs-stay auth registration-result">
        <h1 tabIndex={-1} ref={heading}>
          Your sign-in has to wait
        </h1>
        <p role="alert">
          {waitMessage(state.retryAfter)} Google already confirmed your account,
          so you do not have to start again.
        </p>
        <button
          className="rs-button rs-button--primary"
          type="button"
          onClick={() => {
            // The gateway refused the code before Identity saw it, so it is still unused.
            setState({ status: 'checking' });
            void redeem();
          }}
        >
          Try again
        </button>
        <AuthSwitch>
          <SignInLink href={signIn}>Sign in with your password</SignInLink>
        </AuthSwitch>
      </section>
    );
  }

  if (state.status === 'email-taken') {
    return (
      <section className="portal-page rs-stay auth registration-result">
        <h1 tabIndex={-1} ref={heading}>
          This email already has an account
        </h1>
        <p role="alert">
          Another RoomScanner account uses the email of this Google account.
          Accounts are never joined automatically, so nothing was changed. Sign
          in using your existing method.
        </p>
        <SignInLink href={signIn} className="rs-button rs-button--primary">
          Go to sign in
        </SignInLink>
      </section>
    );
  }

  if (state.status !== 'details') {
    const copy = {
      cancelled: [
        'Google sign-in was cancelled',
        'Nothing was changed. You can try again or sign in with your password.',
      ],
      failed: [
        'Google sign-in did not finish',
        'Something went wrong before Google could confirm your account. Nothing was changed. Try again shortly, or sign in with your password.',
      ],
      expired: [
        'This sign-in has expired',
        'For your security, each Google sign-in works once and for 10 minutes. Start again.',
      ],
      denied: [
        'Google could not confirm your account',
        'Make sure your Google account has a verified email, then try again.',
      ],
      unavailable: [
        'Google sign-in is temporarily unavailable',
        'Try again shortly, or sign in with your email or phone number.',
      ],
      unknown: [
        'We could not confirm your sign-in',
        'No answer came back, so your Google sign-in may or may not have finished. Each one works once. Start again.',
      ],
      unconfirmed: [
        'Your account may already exist',
        'We could not confirm whether it was created. Continue with Google to check. If it exists, you will be signed in. If not, we will ask for your details again.',
      ],
      registered: [
        'You already have an account',
        'This Google account is already registered with RoomScanner. Continue with Google to sign in.',
      ],
    }[state.status];
    return (
      <section className="portal-page rs-stay auth registration-result">
        <h1 tabIndex={-1} ref={heading}>
          {copy[0]}
        </h1>
        <p role={state.status === 'cancelled' ? 'status' : 'alert'}>
          {copy[1]}
        </p>
        <GoogleSignIn
          href={signIn}
          divider={false}
          label={
            state.status === 'registered' || state.status === 'unconfirmed'
              ? 'Continue with Google'
              : 'Try Google again'
          }
        />
        <AuthSwitch>
          <SignInLink href={signIn}>Sign in with your password</SignInLink>
        </AuthSwitch>
      </section>
    );
  }

  const submitting = state.submitting === true;
  return (
    <section className="portal-page rs-stay auth">
      <h1 tabIndex={-1} ref={heading}>
        Finish creating your account
      </h1>
      <p className="auth__lead">
        Google confirmed your email. Add the details RoomScanner needs for
        bookings. You will sign in with Google, so there is no password to set.
      </p>
      <form
        className="registration"
        ref={form}
        method="post"
        onSubmit={(event) => void submit(event)}
        noValidate
        aria-busy={submitting}
      >
        <p className="registration__hint">
          All fields are required except passport number.
        </p>
        <fieldset className="registration__group">
          <legend>Phone</legend>
          <div className="registration__phone">
            <DialCodeField errors={state.errors} />
            <TextField
              name="phone.number"
              label="Phone number"
              type="tel"
              autoComplete="tel-national"
              required
              errors={state.errors}
            />
          </div>
        </fieldset>
        <CountryField errors={state.errors} />
        <TextField
          name="birthday"
          label="Date of birth"
          type="date"
          autoComplete="bday"
          max={localToday()}
          required
          errors={state.errors}
        />
        <TextField
          name="passportNumber"
          label="Passport number (optional)"
          autoComplete="off"
          errors={state.errors}
        />
        {state.emailTaken && (
          <p className="rs-status rs-status--error" role="alert">
            This email already has an account. Accounts are never joined
            automatically, so{' '}
            <SignInLink href={signIn}>
              sign in using your existing method
            </SignInLink>{' '}
            instead.
          </p>
        )}
        {state.message && (
          <p className="rs-status rs-status--error" role="alert">
            {state.message}
          </p>
        )}
        <button
          className="rs-button rs-button--primary"
          type="submit"
          aria-disabled={submitting}
        >
          {submitting ? 'Creating account…' : 'Create account'}
        </button>
        <p className="registration__live" role="status">
          {submitting ? 'Creating your account.' : ''}
        </p>
      </form>
    </section>
  );
}

const api = createSsoApi(undefined, undefined, acrossTabs);

/** Opens the sign-in form in place of this page, so Google's parameters leave the address too. */
function PasswordSignIn() {
  const [href] = useState(savedSignIn);
  useLayoutEffect(() => {
    forgetReturn();
    portalNavigate(href, true);
  }, [href]);
  return null;
}

/** The address Google returns to. A build without Google never reads the reply or calls Identity. */
export function CompleteSignInPage({ href }: { href: string }) {
  if (!googleSignInEnabled()) return <PasswordSignIn />;
  return (
    <CompleteSignIn
      href={href}
      api={api}
      session={portalSession}
      navigate={portalNavigate}
    />
  );
}
