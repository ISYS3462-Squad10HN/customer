import { waitMessage } from '../../shared/http';
import { createState } from '../registration/registrationFlow';
import type { Flow } from '../registration/registrationFlow';
import { newPasswordErrors } from '../registration/registrationRules';
import type { FieldErrors } from '../registration/registrationRules';
import type { PasswordResetApi } from './passwordResetApi';

export type ResetState =
  | { status: 'editing'; errors: FieldErrors; message?: string }
  | { status: 'submitting' | 'changed' | 'gone' | 'malformed' };

export type ResetFlow = Flow<ResetState> & {
  submit: (password: string, repeatPassword: string) => Promise<void>;
};

/**
 * @param onChanged runs once the password has changed, which ends every session of the account
 */
export function createResetFlow(
  api: Pick<PasswordResetApi, 'confirm'>,
  token: string | null,
  onChanged: () => void,
): ResetFlow {
  const store = createState<ResetState>(
    token ? { status: 'editing', errors: {} } : { status: 'malformed' },
  );
  const edit = (errors: FieldErrors, message?: string) =>
    store.set({ status: 'editing', errors, message });

  return {
    getState: store.getState,
    subscribe: store.subscribe,
    async submit(password, repeatPassword) {
      if (!token || store.getState().status !== 'editing') return;
      const errors = newPasswordErrors(password, repeatPassword);
      if (Object.keys(errors).length > 0) {
        edit(errors);
        return;
      }
      store.set({ status: 'submitting' });
      const outcome = await api.confirm({ token, password, repeatPassword });
      switch (outcome.kind) {
        case 'changed':
          onChanged();
          store.set({ status: 'changed' });
          return;
        case 'gone':
        case 'malformed':
          store.set({ status: outcome.kind });
          return;
        case 'invalid':
          edit(
            outcome.errors,
            Object.keys(outcome.errors).length > 0
              ? undefined
              : 'This password was not accepted. Try another one.',
          );
          return;
        case 'limited':
          edit({}, waitMessage(outcome.retryAfter));
          return;
        case 'unknown':
          // The change may have happened, so a repeat could wrongly say the link is used up.
          edit(
            {},
            'We could not confirm the change. Try signing in with your new password before you try again here.',
          );
          return;
        case 'unchanged':
          edit(
            {},
            'Your password was not changed. Try again shortly. If your link no longer works, request a new one.',
          );
      }
    },
  };
}
