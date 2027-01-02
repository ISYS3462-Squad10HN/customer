import { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { followPortalLink } from '../../app/navigation';
import { rememberedSignIn } from '../../app/returnDestination';
import { authSwitchHref } from '../../app/routes';
import { NextSignIn, Result, linkToken } from '../registration/ActivatePage';
import { TextField, focusFirstError } from '../registration/RegisterPage';
import { portalSession } from '../sign-in/session';
import { createPasswordResetApi } from './passwordResetApi';
import { createResetFlow } from './passwordResetFlow';
import type { ResetFlow } from './passwordResetFlow';

function NewLink({ signInHref }: { signInHref: string }) {
  const href = authSwitchHref('/forgot-password', signInHref);
  return (
    <a
      className="rs-button rs-button--primary"
      href={href}
      onClick={(event) => followPortalLink(event, href)}
    >
      Get a new link
    </a>
  );
}

export function ResetPasswordView({
  flow,
  signInHref = '/sign-in',
}: {
  flow: ResetFlow;
  signInHref?: string;
}) {
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  const form = useRef<HTMLFormElement>(null);
  useEffect(() => {
    if (state.status === 'editing') focusFirstError(form.current, state.errors);
  }, [state]);

  if (state.status === 'changed') {
    return (
      <Result title="Password changed">
        <NextSignIn href={signInHref}>
          Your new password is saved, and we signed you out on every device.
        </NextSignIn>
      </Result>
    );
  }
  if (state.status === 'gone') {
    return (
      <Result title="Link no longer works">
        <p>This reset link has expired or was already used.</p>
        <NewLink signInHref={signInHref} />
      </Result>
    );
  }
  if (state.status === 'malformed') {
    return (
      <Result title="Link not recognised">
        <p>
          This reset link is incomplete. Open the full link from your email, or
          ask for a new one.
        </p>
        <NewLink signInHref={signInHref} />
      </Result>
    );
  }
  const submitting = state.status === 'submitting';
  const errors = state.status === 'editing' ? state.errors : {};
  const message = state.status === 'editing' ? state.message : undefined;
  return (
    <section className="portal-page rs-stay auth registration-result">
      <h1>Set a new password</h1>
      <p>This signs you out on every device.</p>
      <form
        className="registration"
        ref={form}
        method="post"
        noValidate
        aria-busy={submitting}
        onSubmit={(event) => {
          event.preventDefault();
          const values = new FormData(event.currentTarget);
          // Passwords are sent exactly as typed.
          void flow.submit(
            String(values.get('password') ?? ''),
            String(values.get('repeatPassword') ?? ''),
          );
        }}
      >
        <TextField
          name="password"
          label="New password"
          hint="At least 8 characters, with an uppercase letter, a number and a special character."
          type="password"
          autoComplete="new-password"
          required
          errors={errors}
        />
        <TextField
          name="repeatPassword"
          label="Repeat new password"
          type="password"
          autoComplete="new-password"
          required
          errors={errors}
        />
        {message && (
          <p className="rs-status rs-status--error" role="alert">
            {message}
          </p>
        )}
        {/* aria-disabled keeps keyboard focus here while the request is pending. */}
        <button
          className="rs-button rs-button--primary"
          type="submit"
          aria-disabled={submitting}
        >
          {submitting ? 'Saving…' : 'Save new password'}
        </button>
      </form>
      {/* Outside the busy form, so the pending message is read while the request runs. */}
      <p className="registration__live" role="status">
        {submitting ? 'Saving your new password.' : ''}
      </p>
    </section>
  );
}

const api = createPasswordResetApi();

function ResetPassword({ token }: { token: string | null }) {
  // Identity has ended the session that this browser may still show.
  const [flow] = useState(() =>
    createResetFlow(api, token, portalSession.signOut),
  );
  const [signInHref] = useState(() => rememberedSignIn());
  return <ResetPasswordView flow={flow} signInHref={signInHref} />;
}

export function ResetPasswordPage({ href }: { href: string }) {
  const token = linkToken(href);
  // Opening a different link in the same tab starts again.
  return <ResetPassword key={token ?? ''} token={token} />;
}
