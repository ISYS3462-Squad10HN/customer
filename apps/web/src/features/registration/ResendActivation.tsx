import { useState, useSyncExternalStore } from 'react';
import { EmailRequestForm } from './EmailRequestForm';
import type { RegistrationApi } from './registrationApi';
import { createResendFlow } from './registrationFlow';
import type { ResendFlow } from './registrationFlow';
import { useResendWait } from './resendWait';

/**
 * Requests another activation link (CP-REG-S03). The answer is the same for every valid email, so
 * the page never says whether an account exists.
 */
export function ResendActivation({ flow }: { flow: ResendFlow }) {
  return (
    <EmailRequestForm
      flow={flow}
      button="Send new link"
      spaced
      confirmation={(email) => (
        <>
          If {email} has an account that needs activation, we’ll send a new
          link. Older links may stop working, so use the newest email.
        </>
      )}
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
  const wait = useResendWait(email);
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
          if (wait === 0) void flow.resend(email);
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
            We’ll send a new link to <strong>{state.email}</strong>. Older links
            may stop working, so use the newest email. If it does not arrive,
            check your spam folder.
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
