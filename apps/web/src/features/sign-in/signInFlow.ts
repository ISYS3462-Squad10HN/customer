import { waitMessage } from '../../shared/http';
import type { Flow } from '../registration/registrationFlow';
import type { SessionStore } from './session';
import type { SignInApi } from './signInApi';
import { validateSignIn } from './signInRules';
import type { LocalLogin, SignInErrors } from './signInRules';

export type SignInState =
  | {
      status: 'editing';
      errors: SignInErrors;
      message?: string;
      /** The password was right, but the account still waits for activation. */
      inactive?: { email?: string };
    }
  | { status: 'submitting' | 'signed-in' };

export type SignInFlow = Flow<SignInState> & {
  submit: (input: LocalLogin) => Promise<void>;
  /** Abandons a pending attempt, for example when the page is left. */
  cancel: () => void;
};

function minutes(seconds?: number) {
  const count = Math.max(1, Math.ceil((seconds ?? 900) / 60));
  return `${count} ${count === 1 ? 'minute' : 'minutes'}`;
}

export function signInMessage(
  outcome: Exclude<
    Awaited<ReturnType<SignInApi['signIn']>>,
    { kind: 'signed-in' | 'invalid' }
  >,
) {
  switch (outcome.kind) {
    case 'rejected':
      // One message for an unknown identifier or a wrong password (#77).
      return 'The email, phone number or password is incorrect.';
    case 'not-activated':
      return 'Activate your account first, using the link in your activation email.';
    case 'locked':
      return `Too many failed attempts. Try again in ${minutes(outcome.retryAfter)}, or reset your password to unlock your account now.`;
    case 'limited':
      return waitMessage(outcome.retryAfter);
    case 'unavailable':
      return 'Sign-in is temporarily unavailable. Try again shortly.';
  }
}

export function createSignInFlow(
  api: SignInApi,
  session: Pick<SessionStore, 'signIn' | 'getGeneration'>,
): SignInFlow {
  let state: SignInState = { status: 'editing', errors: {} };
  let pending: AbortController | undefined;
  const listeners = new Set<() => void>();
  const set = (next: SignInState) => {
    state = next;
    for (const listener of listeners) listener();
  };

  return {
    getState: () => state,
    subscribe(listener) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    cancel() {
      pending?.abort();
      pending = undefined;
    },
    async submit(input) {
      // A double click must not count as two failed attempts towards the lockout.
      if (state.status !== 'editing') return;
      const errors = validateSignIn(input);
      if (Object.keys(errors).length > 0) {
        set({ status: 'editing', errors });
        return;
      }
      set({ status: 'submitting' });
      const attempt = new AbortController();
      pending = attempt;
      const generation = session.getGeneration();
      const outcome = await api.signIn(input, attempt.signal);
      // A newer sign-in, a sign-out or leaving the page makes this answer obsolete: never let it
      // replace the session that exists now.
      if (attempt.signal.aborted || session.getGeneration() !== generation) {
        if (pending === attempt) pending = undefined;
        set({ status: 'editing', errors: {} });
        return;
      }
      pending = undefined;
      if (outcome.kind === 'signed-in') {
        set({ status: 'signed-in' });
        // The shell then moves to returnTo or Account.
        session.signIn(outcome.session);
        return;
      }
      if (outcome.kind === 'invalid') {
        set({
          status: 'editing',
          errors: outcome.errors,
          message:
            Object.keys(outcome.errors).length > 0
              ? undefined
              : 'Check your details and try again.',
        });
        return;
      }
      set({
        status: 'editing',
        errors: {},
        message: signInMessage(outcome),
        // A phone sign-in does not tell the browser which email the account has.
        ...(outcome.kind === 'not-activated' && {
          inactive: 'email' in input ? { email: input.email } : {},
        }),
      });
    },
  };
}
