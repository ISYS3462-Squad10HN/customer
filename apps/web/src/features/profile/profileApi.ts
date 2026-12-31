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
 * it.
 */
export type Profile = ProfileDetails & {
  email: string;
  authMethod: 'LOCAL' | 'GOOGLE';
  /** A link that works for a few minutes. Every read brings a new one. */
  avatarUrl: string | null;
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

export type UploadOutcome =
  | { kind: 'uploaded'; avatarUrl: string }
  | { kind: 'limited'; retryAfter?: number }
  | { kind: 'too-large' | 'unreadable' }
  /** The link opens the picture that is saved now, whichever that is. */
  | { kind: 'unknown'; avatarUrl?: string };

/** CP-PROFILE-M01, and the server checks both again. */
export const avatarTypes = ['image/jpeg', 'image/png'];
export const avatarMaxBytes = 5 * 1024 * 1024;

export type ProfileApi = {
  read: (signal: AbortSignal) => Promise<ReadOutcome>;
  /** Takes no signal: leaving the page must not cancel an edit that is on its way. */
  save: (patch: ProfilePatch) => Promise<SaveOutcome>;
  /** Replaces the picture. */
  upload: (file: File) => Promise<UploadOutcome>;
};

/** The signed-in customer that a page was opened for. */
export type ProfileOwner = {
  customerId: string;
  /** False once another session has replaced the one that opened the page. */
  isCurrent: () => boolean;
};

const path = '/api/customers/me';

/** Undefined as well when the answer does not name this customer. */
function parse(body: Json, customerId: string): Profile | undefined {
  const { email, phone, countryOfResidence, birthday, authMethod } = body;
  const passportNumber = body.passportNumber ?? null;
  const avatarUrl = body.avatarUrl ?? null;
  const { dialCode, number } = (phone ?? {}) as Json;
  return body.customerId === customerId &&
    typeof email === 'string' &&
    typeof dialCode === 'string' &&
    typeof number === 'string' &&
    typeof countryOfResidence === 'string' &&
    typeof birthday === 'string' &&
    (passportNumber === null || typeof passportNumber === 'string') &&
    (avatarUrl === null || typeof avatarUrl === 'string') &&
    (authMethod === 'LOCAL' || authMethod === 'GOOGLE')
    ? {
        email,
        phone: { dialCode, number },
        countryOfResidence,
        birthday,
        passportNumber,
        authMethod,
        avatarUrl,
      }
    : undefined;
}

/** The signed-in customer's own profile (CP-PROFILE-S01, U01). */
export function createProfileApi(
  request: ApiRequest,
  { customerId, isCurrent }: ProfileOwner,
): ProfileApi {
  const profileIn = async (response: Response) =>
    response.status === 200
      ? parse(await readJson(response), customerId)
      : undefined;

  /**
   * The shared client replaces an expired token for reads only. A refused write changed nothing, so
   * it is safe to send once more. Tabs share the refresh cookie, so the new token may belong to
   * somebody else: the write goes only to the customer who made it.
   */
  async function write(send: () => Promise<Response>) {
    const response = await send();
    if (response.status !== 401) return response;
    const own = await profileIn(await request(path, {}));
    return own && isCurrent() ? send() : response;
  }

  return {
    async read(signal) {
      try {
        const response = await request(path, { signal });
        // Identity has not enabled the profile here.
        if (response.status === 404) return { kind: 'disabled' };
        const profile = await profileIn(response);
        return profile ? { kind: 'profile', profile } : { kind: 'unavailable' };
      } catch {
        return { kind: 'unavailable' };
      }
    },

    async save(patch) {
      try {
        const response = await write(() =>
          request(path, {
            method: 'PATCH',
            headers: { 'Content-Type': 'application/merge-patch+json' },
            body: JSON.stringify(patch),
          }),
        );
        const body = await readJson(response);
        const profile =
          response.status === 200 ? parse(body, customerId) : undefined;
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

    async upload(file) {
      try {
        const response = await write(() =>
          request(path + '/avatar', {
            method: 'PUT',
            headers: { 'Content-Type': file.type },
            body: file,
          }),
        );
        if (response.status === 200) {
          const { avatarUrl } = await readJson(response);
          if (typeof avatarUrl === 'string')
            return { kind: 'uploaded', avatarUrl };
        }
        if (response.status === 400) return { kind: 'unreadable' };
        if (response.status === 413) return { kind: 'too-large' };
        if (response.status === 429) return limited(response);
        // Refused before anything was saved.
        if (response.status === 401) return { kind: 'unknown' };
      } catch {
        // No answer arrived.
      }
      // The picture can be saved without its answer reaching the browser, so ask which one is.
      try {
        const own = await profileIn(await request(path, {}));
        return { kind: 'unknown', avatarUrl: own?.avatarUrl ?? undefined };
      } catch {
        return { kind: 'unknown' };
      }
    },
  };
}
