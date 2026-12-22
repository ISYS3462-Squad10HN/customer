import { useEffect, useRef, useState } from 'react';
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
import { GoogleSignIn, ssoReturnKey } from './GoogleSignIn';
import { createSsoApi } from './ssoApi';
import type { SsoApi, SsoCompletion, SsoProfile } from './ssoApi';

export type CompleteState =
  | { status: 'checking' | 'signed-in' }
  | { status: 'cancelled' | 'expired' | 'denied' | 'unavailable' }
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

// A code works once. React may run an effect twice in development, so each code is redeemed once
// per page load and both runs share the answer.
const redeemed = new Map<string, Promise<SsoCompletion>>();

function savedReturn() {
  try {
    const value = window.sessionStorage.getItem(ssoReturnKey);
    window.sessionStorage.removeItem(ssoReturnKey);
    return value ?? undefined;
  } catch {
    return undefined;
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
  session: Pick<SessionStore, 'signIn' | 'getSession'>;
  navigate: (href: string, replace?: boolean) => void;
}) {
  const [reply] = useState(() => providerReply(href));
  const [state, setState] = useState<CompleteState>(() =>
    reply.error
      ? { status: 'cancelled' }
      : reply.code && reply.state
        ? { status: 'checking' }
        : { status: 'expired' },
  );
  const form = useRef<HTMLFormElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);

  const finish = (signedIn: SignedInSession) => {
    session.signIn(signedIn);
    setState({ status: 'signed-in' });
    const returnTo = savedReturn();
    navigate(
      afterSignIn(
        returnTo ? signInHref(returnTo) : '/sign-in',
        session.getSession(),
      ),
      true,
    );
  };

  useEffect(() => {
    // The code and state must not stay in the address bar or the history.
    window.history.replaceState(null, '', '/sign-in/complete');
    if (state.status !== 'checking') return;
    let active = true;
    let pending = redeemed.get(reply.code);
    if (!pending) {
      pending = api.complete(reply.code, reply.state);
      redeemed.set(reply.code, pending);
    }
    void pending.then((outcome) => {
      if (!active) return;
      if (outcome.kind === 'signed-in') finish(outcome.session);
      else if (outcome.kind === 'registration')
        setState({
          status: 'details',
          token: outcome.registrationToken,
          errors: {},
        });
      else setState({ status: outcome.kind });
    });
    return () => {
      active = false;
    };
    // Runs once for the reply this page opened with.
    // oxlint-disable-next-line react/exhaustive-deps
  }, []);

  useEffect(() => {
    if (state.status === 'details' && !state.submitting) {
      if (Object.keys(state.errors).length)
        focusFirstError(form.current, state.errors);
    } else if (state.status !== 'checking') {
      heading.current?.focus();
    }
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
    const outcome = await api.register(state.token, profile);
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
        setState({
          ...state,
          submitting: false,
          errors: {},
          message:
            'This Google account is already registered. Continue with Google again to sign in.',
        });
        return;
      case 'expired':
        setState({ status: 'expired' });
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

  if (state.status !== 'details') {
    const copy = {
      cancelled: [
        'Google sign-in was cancelled',
        'Nothing was changed. You can try again or sign in with your password.',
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
    }[state.status];
    return (
      <section className="portal-page rs-stay auth registration-result">
        <h1 tabIndex={-1} ref={heading}>
          {copy[0]}
        </h1>
        <p role={state.status === 'cancelled' ? 'status' : 'alert'}>
          {copy[1]}
        </p>
        <GoogleSignIn href="/sign-in" label="Try Google again" />
        <AuthSwitch>
          <SignInLink>Sign in with your password</SignInLink>
        </AuthSwitch>
      </section>
    );
  }

  const submitting = state.submitting === true;
  return (
    <section className="portal-page rs-stay auth">
      <h1>Finish creating your account</h1>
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
            This Google email already has a RoomScanner account. Accounts are
            never joined automatically, so{' '}
            <SignInLink>sign in with your password</SignInLink> instead.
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

export function CompleteSignInPage({ href }: { href: string }) {
  return (
    <CompleteSignIn
      href={href}
      api={api}
      session={portalSession}
      navigate={portalNavigate}
    />
  );
}
