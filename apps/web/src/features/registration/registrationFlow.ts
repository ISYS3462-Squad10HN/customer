import { waitMessage } from '../../shared/http';
import { activationRequested } from './resendWait';
import type {
  ActivationOutcome,
  RegistrationApi,
  ResendOutcome,
} from './registrationApi';
import { emailError, validateRegistration } from './registrationRules';
import type { FieldErrors, LocalRegistration } from './registrationRules';

/** Headless state for the two public account flows. Views own markup and focus. */
export type Flow<State> = {
  getState: () => State;
  subscribe: (listener: () => void) => () => void;
};

export function createState<State>(initial: State) {
  let state = initial;
  const listeners = new Set<() => void>();
  return {
    getState: () => state,
    set(next: State) {
      state = next;
      for (const listener of listeners) listener();
    },
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
  };
}

export type RegistrationState =
  | { status: 'editing'; errors: FieldErrors; message?: string }
  | { status: 'submitting' }
  | { status: 'created'; email: string; emailSent: boolean };

export type RegistrationFlow = Flow<RegistrationState> & {
  submit: (input: LocalRegistration) => Promise<void>;
};

export function createRegistrationFlow(
  api: Pick<RegistrationApi, 'register'>,
): RegistrationFlow {
  const store = createState<RegistrationState>({
    status: 'editing',
    errors: {},
  });
  const edit = (errors: FieldErrors, message?: string) =>
    store.set({ status: 'editing', errors, message });

  return {
    getState: store.getState,
    subscribe: store.subscribe,
    async submit(input) {
      // A double click or a second Enter must not send a second registration.
      if (store.getState().status !== 'editing') return;
      const errors = validateRegistration(input);
      if (Object.keys(errors).length > 0) {
        edit(errors);
        return;
      }
      store.set({ status: 'submitting' });
      const outcome = await api.register(input);
      switch (outcome.kind) {
        case 'created':
          activationRequested(input.email);
          store.set({
            status: 'created',
            email: input.email,
            emailSent: outcome.emailSent,
          });
          return;
        case 'invalid':
          edit(
            outcome.errors,
            Object.keys(outcome.errors).length > 0
              ? undefined
              : 'Some details were not accepted. Check the form and try again.',
          );
          return;
        case 'email-taken':
          edit({
            email:
              'This email is already registered. Sign in, or use another email.',
          });
          return;
        case 'phone-taken':
          edit({
            'phone.number':
              'This phone number is already registered. Use another number.',
          });
          return;
        case 'limited':
          edit({}, waitMessage(outcome.retryAfter));
          return;
        case 'unavailable':
          edit(
            {},
            'Registration is temporarily unavailable. Your details are still here, so you can try again.',
          );
          return;
        case 'unknown':
          edit(
            {},
            'We could not confirm whether your account was created. Check your connection and try again. If your email is then shown as already registered, look for the activation email.',
          );
      }
    },
  };
}

export type ActivationState =
  | { status: 'ready'; message?: string }
  | { status: 'activating' | 'activated' | 'malformed' | 'gone' };

export type ActivationFlow = Flow<ActivationState> & {
  activate: () => Promise<void>;
};

function afterActivation(outcome: ActivationOutcome): ActivationState {
  switch (outcome.kind) {
    case 'limited':
      return { status: 'ready', message: waitMessage(outcome.retryAfter) };
    case 'unavailable':
      return {
        status: 'ready',
        message: 'Activation is temporarily unavailable. Try again shortly.',
      };
    case 'unknown':
      return {
        status: 'ready',
        message:
          'We could not confirm the activation. Check your connection and try again.',
      };
    default:
      return { status: outcome.kind };
  }
}

export function createActivationFlow(
  api: Pick<RegistrationApi, 'activate'>,
  token: string | null,
): ActivationFlow {
  const store = createState<ActivationState>({
    status: token ? 'ready' : 'malformed',
  });

  return {
    getState: store.getState,
    subscribe: store.subscribe,
    async activate() {
      if (!token || store.getState().status !== 'ready') return;
      store.set({ status: 'activating' });
      store.set(afterActivation(await api.activate(token)));
    },
  };
}

export type ResendState =
  | { status: 'editing'; error?: string; message?: string }
  | { status: 'sending' }
  | { status: 'accepted'; email: string };

export type ResendFlow = Flow<ResendState> & {
  resend: (email: string) => Promise<void>;
};

export function createResendFlow(
  api: Pick<RegistrationApi, 'resendActivation'>,
): ResendFlow {
  return createEmailRequestFlow(async (email) => {
    const outcome = await api.resendActivation(email);
    if (outcome.kind === 'accepted') activationRequested(email);
    return outcome;
  });
}

/** Asks for an emailed link. Every valid email gets the same answer. */
export function createEmailRequestFlow(
  request: (email: string) => Promise<ResendOutcome>,
): ResendFlow {
  const store = createState<ResendState>({ status: 'editing' });

  return {
    getState: store.getState,
    subscribe: store.subscribe,
    async resend(typed) {
      if (store.getState().status === 'sending') return;
      const email = typed.trim();
      const error = emailError(email);
      if (error) {
        store.set({ status: 'editing', error });
        return;
      }
      store.set({ status: 'sending' });
      const outcome = await request(email);
      switch (outcome.kind) {
        case 'accepted':
          store.set({ status: 'accepted', email });
          return;
        case 'invalid':
          store.set({
            status: 'editing',
            error: 'This email was not accepted. Check it and try again.',
          });
          return;
        case 'limited':
          store.set({
            status: 'editing',
            message: waitMessage(outcome.retryAfter),
          });
          return;
        default:
          store.set({
            status: 'editing',
            message:
              outcome.kind === 'unknown'
                ? 'We could not confirm your request. Check your connection and try again.'
                : 'We cannot send a new link right now. Try again shortly.',
          });
      }
    },
  };
}
