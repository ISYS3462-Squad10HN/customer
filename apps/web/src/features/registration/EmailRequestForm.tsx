import {
  useEffect,
  useId,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import type { ReactNode } from 'react';
import { FieldShell, describedBy } from './FieldShell';
import type { ResendFlow } from './registrationFlow';
import { useResendWait } from './resendWait';

/** One email field that asks for an emailed link. */
export function EmailRequestForm({
  flow,
  button,
  confirmation,
  spaced = false,
  children,
}: {
  flow: ResendFlow;
  button: string;
  confirmation: (email: ReactNode) => ReactNode;
  /** Waits between two activation emails to the same address. */
  spaced?: boolean;
  children?: ReactNode;
}) {
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  const id = useId();
  const input = useRef<HTMLInputElement>(null);
  const [email, setEmail] = useState('');
  const sending = state.status === 'sending';
  const { seconds: wait, mayResend } = useResendWait(spaced ? email : '');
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
        if (mayResend()) void flow.resend(email);
      }}
    >
      {children}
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
        aria-disabled={sending || wait > 0}
      >
        {sending ? 'Sending…' : wait > 0 ? `${button} in ${wait}s` : button}
      </button>
      <div role="status">
        {state.status === 'accepted' && (
          <p className="rs-status">
            {confirmation(<strong>{state.email}</strong>)}
          </p>
        )}
      </div>
    </form>
  );
}
