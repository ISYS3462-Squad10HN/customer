import { useState, useSyncExternalStore } from 'react';
import type { ReactNode } from 'react';
import { EmailRequestForm } from './EmailRequestForm';
import type { RegistrationApi } from './registrationApi';
import { createResendFlow } from './registrationFlow';
import type { ResendFlow } from './registrationFlow';
import { useResendWait } from './resendWait';

/** The answer is the same for every valid email, so this never says whether an account exists. */
const confirmation = (email: ReactNode) => (
  <>
    If {email} has an account that needs activation, we’ll send a new link.
    Older links may stop working, so use the newest email.
  </>
);

/** Requests another activation link (CP-REG-S03). */
export function ResendActivation({ flow }: { flow: ResendFlow }) {
  return (
    <EmailRequestForm
      flow={flow}
      button="Send new link"
      spaced
      confirmation={confirmation}
    >
      <h2 className="registration__subheading">Get a new link</h2>
    </EmailRequestForm>
  );
}

/** The same request as one button, where the address is already known. */
function ResendButton({ flow, email }: { flow: ResendFlow; email: string }) {
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  const sending = state.status === 'sending';
  const { seconds: wait, mayResend } = useResendWait(email);
  const problem =
    state.status === 'editing' ? (state.error ?? state.message) : undefined;
  return (
    <div className="registration">
      {/* aria-disabled keeps keyboard focus here while the request is pending. */}
      <button
        className="rs-button"
        type="button"
        aria-disabled={sending || wait > 0}
        onClick={() => {
          if (mayResend()) void flow.resend(email);
        }}
      >
        {sending
          ? 'Sending…'
          : wait > 0
            ? `Resend email in ${wait}s`
            : 'Resend email'}
      </button>
      {problem && (
        <p className="rs-status rs-status--error" role="alert">
          {problem}
        </p>
      )}
      <div role="status">
        {state.status === 'accepted' && (
          <p className="rs-status">
            {confirmation(<strong>{state.email}</strong>)} If it does not
            arrive, check your spam folder.
          </p>
        )}
      </div>
    </div>
  );
}

/**
 * For a customer whose activation email did not arrive. Signing in by phone does not reveal the
 * email of the account, so that customer types it.
 */
export function ResendEmail({
  api,
  email,
}: {
  api: Pick<RegistrationApi, 'resendActivation'>;
  email?: string;
}) {
  const [flow] = useState(() => createResendFlow(api));
  return email === undefined ? (
    <ResendActivation flow={flow} />
  ) : (
    <ResendButton flow={flow} email={email} />
  );
}
