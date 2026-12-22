import { requestApi } from '../../shared/http';
import { isRegistrationField } from './registrationRules';
import type { FieldErrors, LocalRegistration } from './registrationRules';

export type RegistrationOutcome =
  | { kind: 'created'; emailSent: boolean }
  | { kind: 'invalid'; errors: FieldErrors }
  | { kind: 'email-taken' | 'phone-taken' | 'unavailable' | 'unknown' }
  | { kind: 'limited'; retryAfter?: number };

export type ActivationOutcome =
  | { kind: 'activated' | 'malformed' | 'gone' | 'unavailable' | 'unknown' }
  | { kind: 'limited'; retryAfter?: number };

export type ResendOutcome =
  | { kind: 'accepted' | 'invalid' | 'unavailable' | 'unknown' }
  | { kind: 'limited'; retryAfter?: number };

export type RegistrationApi = {
  register: (input: LocalRegistration) => Promise<RegistrationOutcome>;
  activate: (token: string) => Promise<ActivationOutcome>;
  resendActivation: (email: string) => Promise<ResendOutcome>;
};

export type Json = Record<string, unknown>;

export async function readJson(response: Response): Promise<Json> {
  try {
    const value: unknown = await response.json();
    return typeof value === 'object' && value !== null ? (value as Json) : {};
  } catch {
    return {};
  }
}

export function limited(response: Response) {
  const seconds = Number(response.headers.get('Retry-After') ?? NaN);
  return {
    kind: 'limited' as const,
    ...(Number.isSafeInteger(seconds) && seconds > 0
      ? { retryAfter: seconds }
      : {}),
  };
}

export function fieldErrors(details: unknown): FieldErrors {
  const errors: FieldErrors = {};
  if (!Array.isArray(details)) return errors;
  for (const item of details as unknown[]) {
    if (typeof item !== 'object' || item === null) continue;
    const { field, issue } = item as Json;
    if (isRegistrationField(field) && typeof issue === 'string') {
      errors[field] ??= issue;
    }
  }
  return errors;
}

export function createPost(
  send: typeof fetch = (input, init) => fetch(input, init),
  timeoutMs = 20_000,
) {
  // Undefined means no answer arrived, so the request may or may not have been processed.
  return async (path: string, body: unknown) => {
    try {
      return await requestApi(
        path,
        {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(body),
          signal: AbortSignal.timeout(timeoutMs),
        },
        send,
      );
    } catch {
      return undefined;
    }
  };
}

export async function emailRequestOutcome(
  response: Response | undefined,
): Promise<ResendOutcome> {
  if (!response || response.status === 504) return { kind: 'unknown' };
  if (response.status === 202) return { kind: 'accepted' };
  if (response.status === 400) return { kind: 'invalid' };
  if (response.status === 429) return limited(response);
  return { kind: 'unavailable' };
}

/** Public registration operations. They carry no session and must not be retried automatically. */
export function createRegistrationApi(
  send?: typeof fetch,
  timeoutMs?: number,
): RegistrationApi {
  const post = createPost(send, timeoutMs);

  return {
    async register(input) {
      const response = await post('/api/auth/registrations', input);
      if (!response) return { kind: 'unknown' };
      if (response.status === 429) return limited(response);
      const body = await readJson(response);
      if (response.status === 201) {
        // Claim the email was sent only when Identity says so.
        return {
          kind: 'created',
          emailSent: body.activationEmailSent === true,
        };
      }
      if (response.status === 400) {
        return { kind: 'invalid', errors: fieldErrors(body.details) };
      }
      if (response.status === 409 && body.code === 'EMAIL_TAKEN') {
        return { kind: 'email-taken' };
      }
      if (response.status === 409 && body.code === 'PHONE_TAKEN') {
        return { kind: 'phone-taken' };
      }
      // A gateway timeout, unlike other failures, can follow a completed registration.
      return { kind: response.status === 504 ? 'unknown' : 'unavailable' };
    },

    async activate(token) {
      const response = await post('/api/auth/activations', { token });
      if (!response || response.status === 504) return { kind: 'unknown' };
      if (response.status === 200) return { kind: 'activated' };
      if (response.status === 400) return { kind: 'malformed' };
      if (response.status === 410) return { kind: 'gone' };
      if (response.status === 429) return limited(response);
      return { kind: 'unavailable' };
    },

    async resendActivation(email) {
      return emailRequestOutcome(
        await post('/api/auth/activations/resend', { email }),
      );
    },
  };
}
