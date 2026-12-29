import {
  createPost,
  emailRequestOutcome,
  fieldErrors,
  readJson,
} from '../registration/registrationApi';
import type { Json, ResendOutcome } from '../registration/registrationApi';
import type { FieldErrors } from '../registration/registrationRules';
import { limited } from '../../shared/http';
import type { Limited } from '../../shared/http';

export type NewPassword = {
  token: string;
  password: string;
  repeatPassword: string;
};

export type ResetOutcome =
  | { kind: 'changed' | 'malformed' | 'gone' | 'unchanged' | 'unknown' }
  | { kind: 'invalid'; errors: FieldErrors }
  | Limited;

export type PasswordResetApi = {
  request: (email: string) => Promise<ResendOutcome>;
  confirm: (input: NewPassword) => Promise<ResetOutcome>;
};

function refusesToken(details: unknown) {
  return (
    Array.isArray(details) &&
    details.some((item: Json | null) => item?.field === 'token')
  );
}

/** Public password reset operations (#19). They carry no session and are never retried. */
export function createPasswordResetApi(send?: typeof fetch): PasswordResetApi {
  const post = createPost(send);
  return {
    async request(email) {
      return emailRequestOutcome(
        await post('/api/auth/password-resets', { email }),
      );
    },
    async confirm(input) {
      const response = await post('/api/auth/password-resets/confirm', input);
      if (!response) return { kind: 'unknown' };
      if (response.status === 200) return { kind: 'changed' };
      if (response.status === 410) return { kind: 'gone' };
      if (response.status === 429) return limited(response);
      // The gateway refuses these before Identity sees them, so nothing was saved and the link is
      // unused.
      if (response.status === 413 || response.status === 415)
        return { kind: 'unchanged' };
      const { code, details } = await readJson(response);
      // Once Identity has the request, it alone knows that nothing was saved, and only this code
      // says so. Any other failure, from Identity or the gateway, may follow a saved change.
      if (response.status === 503 && code === 'PASSWORD_NOT_CHANGED')
        return { kind: 'unchanged' };
      if (response.status !== 400) return { kind: 'unknown' };
      return refusesToken(details)
        ? { kind: 'malformed' }
        : { kind: 'invalid', errors: fieldErrors(details) };
    },
  };
}
