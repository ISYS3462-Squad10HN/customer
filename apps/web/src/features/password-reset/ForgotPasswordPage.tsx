import { useState } from 'react';
import { rememberDestination } from '../../app/returnDestination';
import { authSwitchHref } from '../../app/routes';
import { EmailRequestForm } from '../registration/EmailRequestForm';
import { AuthSwitch, SignInLink } from '../registration/RegisterPage';
import { createEmailRequestFlow } from '../registration/registrationFlow';
import type { ResendFlow } from '../registration/registrationFlow';
import { createPasswordResetApi } from './passwordResetApi';

/** Asks for a reset link (#19). The page never says whether an account exists. */
export function ForgotPasswordView({
  flow,
  signInHref = '/sign-in',
}: {
  flow: ResendFlow;
  signInHref?: string;
}) {
  return (
    <section className="portal-page rs-stay auth registration-result">
      <h1>Forgot your password?</h1>
      <p>Enter your account’s email and we’ll send a link to set a new one.</p>
      <EmailRequestForm
        flow={flow}
        button="Send reset link"
        confirmation={(email) => (
          <>
            If {email} has an active account with a password, we’ll send a reset
            link. It works once, for 1 hour.
          </>
        )}
      />
      <AuthSwitch>
        Remember it? <SignInLink href={signInHref}>Sign in</SignInLink>
      </AuthSwitch>
    </section>
  );
}

const api = createPasswordResetApi();

export function ForgotPasswordPage({
  href = '/forgot-password',
}: {
  href?: string;
}) {
  const [flow] = useState(() =>
    createEmailRequestFlow((email) => {
      rememberDestination(href);
      return api.request(email);
    }),
  );
  return (
    <ForgotPasswordView
      flow={flow}
      signInHref={authSwitchHref('/sign-in', href)}
    />
  );
}
