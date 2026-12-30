import { limited } from '../../shared/http';
import type { ApiRequest } from '../../shared/http';
import { fieldErrors, readJson } from '../registration/registrationApi';
import type { Json } from '../registration/registrationApi';
import type {
  FieldErrors,
  ProfileDetails,
} from '../registration/registrationRules';

/**
 * CustomerProfile from the pinned contract. The portal reads membership from Commerce, which owns
 * it, and avatars do not exist yet.
 */
export type Profile = ProfileDetails & {
  email: string;
  authMethod: 'LOCAL' | 'GOOGLE';
};

/** CustomerProfilePatch: only the fields to change. A null passport number removes it. */
export type ProfilePatch = Partial<ProfileDetails>;

export type ReadOutcome =
  { kind: 'profile'; profile: Profile } | { kind: 'disabled' | 'unavailable' };

export type SaveOutcome =
  | { kind: 'profile'; profile: Profile }
  | { kind: 'invalid'; errors: FieldErrors }
  | { kind: 'limited'; retryAfter?: number }
  | { kind: 'phone-taken' | 'unknown' };

export type ProfileApi = {
  read: (signal: AbortSignal) => Promise<ReadOutcome>;
  /** Takes no signal: leaving the page must not cancel an edit that is on its way. */
  save: (patch: ProfilePatch) => Promise<SaveOutcome>;
};

const path = '/api/customers/me';

function parse(body: Json): Profile | undefined {
  const { email, phone, countryOfResidence, birthday, authMethod } = body;
  const passportNumber = body.passportNumber ?? null;
  const { dialCode, number } = (phone ?? {}) as Json;
  return typeof email === 'string' &&
    typeof dialCode === 'string' &&
    typeof number === 'string' &&
    typeof countryOfResidence === 'string' &&
    typeof birthday === 'string' &&
    (passportNumber === null || typeof passportNumber === 'string') &&
    (authMethod === 'LOCAL' || authMethod === 'GOOGLE')
    ? {
        email,
        phone: { dialCode, number },
        countryOfResidence,
        birthday,
        passportNumber,
        authMethod,
      }
    : undefined;
}

/** The signed-in customer's own profile (CP-PROFILE-S01, U01). */
export function createProfileApi(request: ApiRequest): ProfileApi {
  return {
    async read(signal) {
      try {
        const response = await request(path, { signal });
        // Identity has not enabled the profile here.
        if (response.status === 404) return { kind: 'disabled' };
        const profile =
          response.status === 200 ? parse(await readJson(response)) : undefined;
        return profile ? { kind: 'profile', profile } : { kind: 'unavailable' };
      } catch {
        return { kind: 'unavailable' };
      }
    },

    async save(patch) {
      const send = () =>
        request(path, {
          method: 'PATCH',
          headers: { 'Content-Type': 'application/merge-patch+json' },
          body: JSON.stringify(patch),
        });
      try {
        let response = await send();
        if (response.status === 401) {
          // The shared client replaces an expired token for reads only. A refused edit changed
          // nothing, so it is safe to send once more.
          const read = await request(path, {});
          if (read.status === 200) response = await send();
        }
        const body = await readJson(response);
        const profile = response.status === 200 ? parse(body) : undefined;
        if (profile) return { kind: 'profile', profile };
        if (response.status === 400) {
          return { kind: 'invalid', errors: fieldErrors(body.details) };
        }
        if (response.status === 409 && body.code === 'PHONE_TAKEN') {
          return { kind: 'phone-taken' };
        }
        if (response.status === 429) return limited(response);
      } catch {
        // No answer arrived.
      }
      // An edit can be saved without its answer reaching the browser.
      return { kind: 'unknown' };
    },
  };
}
