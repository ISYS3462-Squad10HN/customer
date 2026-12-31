import { limited, requestApi, unanswered } from '../../shared/http';
import type { ApiOptions, Limited } from '../../shared/http';
import { readJson, readSession } from '../sign-in/signInApi';
import type { SignedInSession } from '../sign-in/signInApi';
import type { Exclusive } from '../sign-in/sessionKeeper';
import { isRegistrationField } from '../registration/registrationRules';
import type { FieldErrors } from '../registration/registrationRules';

/** The only provider in the pinned contract's SsoProvider enum. */
export const ssoProvider = 'google';

/** SsoRegistration without the token: the fields Google does not supply. */
export type SsoProfile = {
  phone: { dialCode: string; number: string };
  countryOfResidence: string;
  birthday: string;
  passportNumber: string | null;
};

export type SsoCompletion =
  | { kind: 'signed-in'; session: SignedInSession }
  | { kind: 'registration'; registrationToken: string; missingFields: string[] }
  | { kind: 'expired' | 'denied' | 'email-taken' | 'unavailable' }
  /**
   * Refused before Identity saw it, so this attempt did not use up the code. It can still expire
   * during the wait, and then the answer is expired or denied.
   */
  | Limited
  /** No usable answer. The code works once and may be used up, so it is never sent again. */
  | { kind: 'unknown' };

export type SsoRegistrationOutcome =
  | { kind: 'signed-in'; session: SignedInSession }
  | { kind: 'invalid'; errors: FieldErrors }
  | { kind: 'email-taken' | 'phone-taken' | 'account-exists' | 'expired' }
  /** Refused before Identity saw it, or never sent, so nothing was created. */
  | { kind: 'unavailable' }
  | Limited
  /**
   * The account may exist now: no usable answer came back, or Identity answered 503. It can create
   * the account and then fail to open the session, and a 503 does not say which part failed.
   */
  | { kind: 'unknown' };

export type SsoApi = {
  /** An aborted signal means the page was left: a request still waiting its turn is not sent. */
  complete: (
    code: string,
    state: string,
    signal?: AbortSignal,
  ) => Promise<SsoCompletion>;
  register: (
    registrationToken: string,
    profile: SsoProfile,
    signal?: AbortSignal,
  ) => Promise<SsoRegistrationOutcome>;
};

/**
 * startSsoAuthorization. The browser leaves the portal for Google, so this is a plain link, and the
 * API sets the state cookie on the way.
 */
export function ssoStartHref(returnTo?: string) {
  const base = `/api/auth/sso/${ssoProvider}/authorization`;
  return returnTo ? `${base}?${new URLSearchParams({ returnTo })}` : base;
}

function details(body: Record<string, unknown>) {
  return Array.isArray(body.details) ? (body.details as unknown[]) : [];
}

function names(body: Record<string, unknown>) {
  return details(body).flatMap((item) =>
    typeof item === 'object' && item !== null
      ? [(item as Record<string, unknown>).field]
      : [],
  );
}

function fieldErrors(body: Record<string, unknown>): FieldErrors {
  const errors: FieldErrors = {};
  for (const item of details(body)) {
    if (typeof item !== 'object' || item === null) continue;
    const { field, issue } = item as Record<string, unknown>;
    if (isRegistrationField(field) && typeof issue === 'string') {
      errors[field] ??= issue;
    }
  }
  return errors;
}

/** completeSsoAuthorization and completeSsoRegistration (CP-REG-U01–U03, CP-LOGIN-U01). */
export function createSsoApi(
  send: typeof fetch = (input, init) => fetch(input, init),
  timeoutMs = 15_000,
  exclusive: Exclusive = (work) => work(),
): SsoApi {
  // Undefined means that no answer arrived. Only a page that was left stops it before it is sent.
  const request = async (path: string, init: ApiOptions) => {
    init.signal?.throwIfAborted();
    try {
      return await requestApi(
        path,
        {
          ...init,
          // The state cookie goes out and the refresh cookie comes back, both same-origin.
          credentials: 'same-origin',
          signal: AbortSignal.any([
            ...(init.signal ? [init.signal] : []),
            AbortSignal.timeout(timeoutMs),
          ]),
        },
        send,
      );
    } catch {
      return undefined;
    }
  };

  return {
    // A refresh that finishes later would replace the cookie set here, so the two take turns.
    complete: (code, state, signal) =>
      exclusive(async (): Promise<SsoCompletion> => {
        const response = await request(
          `/api/auth/sso/${ssoProvider}/callback?${new URLSearchParams({ code, state })}`,
          { method: 'GET', signal },
        );
        if (unanswered(response)) return { kind: 'unknown' };
        if (response.status === 429) return limited(response);
        const body = await readJson(response);
        if (response.status === 200 && body.status === 'AUTHENTICATED') {
          const session = readSession(body);
          return session ? { kind: 'signed-in', session } : { kind: 'unknown' };
        }
        if (
          response.status === 200 &&
          body.status === 'REGISTRATION_REQUIRED' &&
          typeof body.registrationToken === 'string' &&
          body.registrationToken
        ) {
          return {
            kind: 'registration',
            registrationToken: body.registrationToken,
            missingFields: Array.isArray(body.missingFields)
              ? body.missingFields.filter((field) => typeof field === 'string')
              : [],
          };
        }
        if (response.status === 400) return { kind: 'expired' };
        if (response.status === 401) return { kind: 'denied' };
        if (response.status === 409 && body.code === 'EMAIL_TAKEN') {
          return { kind: 'email-taken' };
        }
        return { kind: response.status === 200 ? 'unknown' : 'unavailable' };
      }).catch(() => ({ kind: 'unavailable' }) as const),

    register: (registrationToken, profile, signal) =>
      exclusive(async (): Promise<SsoRegistrationOutcome> => {
        const response = await request('/api/auth/sso/registrations', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ registrationToken, ...profile }),
          signal,
        });
        if (unanswered(response)) return { kind: 'unknown' };
        if (response.status === 429) return limited(response);
        const body = await readJson(response);
        if (response.status === 201) {
          const session = readSession(body);
          return session ? { kind: 'signed-in', session } : { kind: 'unknown' };
        }
        if (response.status === 400) {
          return names(body).includes('registrationToken')
            ? { kind: 'expired' }
            : { kind: 'invalid', errors: fieldErrors(body) };
        }
        if (response.status === 409) {
          if (body.code === 'EMAIL_TAKEN') return { kind: 'email-taken' };
          if (body.code === 'PHONE_TAKEN') return { kind: 'phone-taken' };
          return { kind: 'account-exists' };
        }
        // Only the gateway answers 413 and 415, and it does so before Identity sees the form.
        const refused = response.status === 413 || response.status === 415;
        return { kind: refused ? 'unavailable' : 'unknown' };
      }).catch(() => ({ kind: 'unavailable' }) as const),
  };
}
