import {
  useEffect,
  useId,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import { FieldShell, describedBy } from './FieldShell';
import type { ResendFlow } from './registrationFlow';

/**
 * Requests another activation link (CP-REG-S03). The answer is the same for every valid email, so
 * the page never says whether an account exists.
 */
export function ResendActivation({ flow }: { flow: ResendFlow }) {
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  const id = useId();
  const input = useRef<HTMLInputElement>(null);
  const [email, setEmail] = useState('');
  const sending = state.status === 'sending';
  const error = state.status === 'editing' ? state.error : undefined;
  const message = state.status === 'editing' ? state.message : undefined;

  useEffect(() => {
    if (state.status === 'editing' && state.error) input.current?.focus();
  }, [state]);

  return (
    <form
      className="registration"
      method="post"
      noValidate
      aria-busy={sending}
      onSubmit={(event) => {
        event.preventDefault();
        void flow.resend(email);
      }}
    >
      <h2 className="registration__subheading">Get a new link</h2>
      <FieldShell id={id} label="Email" error={error}>
        <input
          className="rs-field"
          id={id}
          ref={input}
          name="email"
          type="email"
          autoComplete="email"
          required
          value={email}
          onChange={(event) => setEmail(event.target.value)}
          aria-invalid={error ? true : undefined}
          aria-describedby={describedBy(id, undefined, error)}
        />
      </FieldShell>
      {message && (
        <p className="rs-status rs-status--error" role="alert">
          {message}
        </p>
      )}
      {/* aria-disabled keeps keyboard focus here while the request is pending. */}
      <button
        className="rs-button rs-button--primary"
        type="submit"
        aria-disabled={sending}
      >
        {sending ? 'Sending…' : 'Send new link'}
      </button>
      <div role="status">
        {state.status === 'accepted' && (
          <p className="rs-status">
            If <strong>{state.email}</strong> has an account that needs
            activation, we’ll send a new link. Older links may stop working, so
            use the newest email.
          </p>
        )}
      </div>
    </form>
  );
}
