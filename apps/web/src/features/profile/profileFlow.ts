import { waitMessage } from '../../shared/http';
import { createState } from '../registration/registrationFlow';
import type { Flow } from '../registration/registrationFlow';
import { validateProfile } from '../registration/registrationRules';
import type {
  FieldErrors,
  ProfileDetails,
} from '../registration/registrationRules';
import type { Profile, ProfileApi, ProfilePatch } from './profileApi';

type Field = keyof ProfileDetails;
const fields: readonly Field[] = [
  'phone',
  'countryOfResidence',
  'birthday',
  'passportNumber',
];

export type ProfileState =
  | { status: 'loading' | 'disabled' | 'unavailable' }
  | {
      status: 'ready';
      /** The saved values that the form was filled with, updated by each save. */
      profile: Profile;
      /** Grows when the form must show a saved value that it does not have yet. */
      revision: number;
      errors: FieldErrors;
      saving?: boolean;
      /** What went wrong. */
      problem?: string;
      notice?: string;
      /** Fields that were sent without learning whether they were saved. */
      unsure: readonly Field[];
    };

export type ProfileFlow = Flow<ProfileState> & {
  /** Starts a visit to the page. The cleanup drops an answer that is still on its way. */
  open: () => () => void;
  reload: () => Promise<void>;
  save: (entered: ProfileDetails) => Promise<void>;
  /** The customer changed a field, so the last notice no longer describes the form. */
  edited: () => void;
};

/**
 * The fields to send: those that differ from what the page showed. A field the customer left alone
 * is never sent, so an edit from another device is not undone.
 */
export function changes(
  shown: ProfileDetails,
  entered: ProfileDetails,
  unsure: readonly Field[] = [],
): ProfilePatch {
  const changed = fields.filter(
    (field) =>
      unsure.includes(field) ||
      (field === 'phone'
        ? entered.phone.dialCode !== shown.phone.dialCode ||
          entered.phone.number !== shown.phone.number
        : entered[field] !== shown[field]),
  );
  return Object.fromEntries(changed.map((field) => [field, entered[field]]));
}

/** Problems with the fields that are sent. The names are those of ApiError details. */
function problems(patch: ProfilePatch, entered: ProfileDetails): FieldErrors {
  return Object.fromEntries(
    Object.entries(validateProfile(entered)).filter(
      ([name]) => name.split('.')[0]! in patch,
    ),
  );
}

/** Headless state of the Profile page. The view owns markup and focus. */
export function createProfileFlow(
  api: Pick<ProfileApi, 'read' | 'save'>,
): ProfileFlow {
  const store = createState<ProfileState>({ status: 'loading' });
  let visit = new AbortController();
  /** A field changed after the last save was sent. */
  let editedSince = false;

  async function reload() {
    const { signal } = visit;
    store.set({ status: 'loading' });
    const outcome = await api.read(signal);
    if (signal.aborted) return;
    store.set(
      outcome.kind === 'profile'
        ? {
            status: 'ready',
            profile: outcome.profile,
            revision: 0,
            errors: {},
            unsure: [],
          }
        : { status: outcome.kind },
    );
  }

  return {
    getState: store.getState,
    subscribe: store.subscribe,
    reload,
    open() {
      const current = new AbortController();
      visit = current;
      void reload();
      return () => current.abort();
    },
    edited() {
      editedSince = true;
      const state = store.getState();
      if (state.status === 'ready' && state.notice)
        store.set({ ...state, notice: undefined });
    },
    async save(entered) {
      const state = store.getState();
      // A double click or a second Enter must not send the edit twice.
      if (state.status !== 'ready' || state.saving) return;
      const { signal } = visit;
      const show = (next: Partial<typeof state>) =>
        store.set({
          ...state,
          errors: {},
          problem: undefined,
          notice: undefined,
          ...next,
        });

      const patch = changes(state.profile, entered, state.unsure);
      const sent = Object.keys(patch) as Field[];
      if (sent.length === 0) {
        show({ notice: 'There are no changes to save.' });
        return;
      }
      const errors = problems(patch, entered);
      if (Object.keys(errors).length > 0) {
        show({ errors });
        return;
      }
      editedSince = false;
      show({ saving: true });
      const outcome = await api.save(patch);
      if (signal.aborted) return;
      switch (outcome.kind) {
        case 'profile': {
          // Newer typing stays in the form, so the form is not filled with the answer then.
          const profile = editedSince
            ? { ...state.profile, ...patch }
            : outcome.profile;
          // Usually the form already shows the saved values. An edit from another device is new.
          const news = Object.keys(changes(profile, entered)).length > 0;
          show({
            profile,
            revision: state.revision + (news ? 1 : 0),
            unsure: [],
            notice: editedSince
              ? 'Your changes are saved, except what you changed since. Save again to keep that.'
              : 'Your changes are saved.',
          });
          return;
        }
        case 'invalid':
          show(
            Object.keys(outcome.errors).length > 0
              ? { errors: outcome.errors }
              : {
                  problem:
                    'Some details were not accepted. Check them and try again.',
                },
          );
          return;
        case 'phone-taken':
          show({
            errors: {
              'phone.number':
                'This phone number is already registered. Use another number.',
            },
          });
          return;
        case 'limited':
          show({ problem: waitMessage(outcome.retryAfter) });
          return;
        case 'unknown':
          show({
            unsure: sent,
            problem:
              'We could not confirm that your changes were saved. They are still in the form, so save them again shortly.',
          });
      }
    },
  };
}
