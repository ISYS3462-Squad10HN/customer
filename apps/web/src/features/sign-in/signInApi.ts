import { limited, requestApi } from '../../shared/http';
import type { Limited } from '../../shared/http';
import type { Exclusive } from './sessionKeeper';
import { isSignInField } from './signInRules';
import type { LocalLogin, SignInErrors } from './signInRules';

/** The parts of SessionResult the browser keeps. The refresh token stays in its HttpOnly cookie. */
export type SignedInSession = {
  accessToken: string;
  expiresInSeconds: number;
  customerId: string;
  role: 'CUSTOMER' | 'ADMIN';
};

export type SignInOutcome =
  | { kind: 'signed-in'; session: SignedInSession }
  | { kind: 'invalid'; errors: SignInErrors }
  | { kind: 'rejected' | 'not-activated' | 'unavailable' }
  | { kind: 'locked'; retryAfter?: number }
  | Limited;

export type SignInApi = {
  signIn: (input: LocalLogin, signal?: AbortSignal) => Promise<SignInOutcome>;
};

type Json = Record<string, unknown>;

export async function readJson(response: Response): Promise<Json> {
  try {
    const value: unknown = await response.json();
    return typeof value === 'object' && value !== null ? (value as Json) : {};
  } catch {
    return {};
  }
}

function fieldErrors(details: unknown): SignInErrors {
  const errors: SignInErrors = {};
  if (!Array.isArray(details)) return errors;
  for (const item of details as unknown[]) {
    if (typeof item !== 'object' || item === null) continue;
    const { field, issue } = item as Json;
    if (isSignInField(field) && typeof issue === 'string') {
      errors[field] ??= issue;
    }
  }
  return errors;
}

export function readSession(body: Json): SignedInSession | undefined {
  const customer = body.customer as Json | undefined;
  const { accessToken, expiresInSeconds } = body;
  if (
    typeof accessToken !== 'string' ||
    !accessToken ||
    typeof expiresInSeconds !== 'number' ||
    expiresInSeconds <= 0 ||
    typeof customer?.customerId !== 'string' ||
    (customer.role !== 'CUSTOMER' && customer.role !== 'ADMIN')
  ) {
    return undefined;
  }
  return {
    accessToken,
    expiresInSeconds,
    customerId: customer.customerId,
    role: customer.role,
  };
}

/** createLocalSession (CP-LOGIN-S01, M02). Signing in creates no booking, so a retry is safe. */
export function createSignInApi(
  send: typeof fetch = (input, init) => fetch(input, init),
  timeoutMs = 15_000,
  exclusive: Exclusive = (work) => work(),
): SignInApi {
  return {
    // A refresh that finishes later would replace the cookie set here, so the two take turns.
    signIn: (input, signal) =>
      exclusive(() => attempt(input, signal)).catch(() => ({
        kind: 'unavailable',
      })),
  };

  async function attempt(
    input: LocalLogin,
    signal?: AbortSignal,
  ): Promise<SignInOutcome> {
    if (signal?.aborted) return { kind: 'unavailable' };
    let response: Response;
    try {
      response = await requestApi(
        '/api/auth/sessions',
        {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          // The refresh token comes back as a same-origin HttpOnly cookie.
          credentials: 'same-origin',
          body: JSON.stringify(input),
          signal: signal
            ? AbortSignal.any([signal, AbortSignal.timeout(timeoutMs)])
            : AbortSignal.timeout(timeoutMs),
        },
        send,
      );
    } catch {
      return { kind: 'unavailable' };
    }
    switch (response.status) {
      case 200: {
        const session = readSession(await readJson(response));
        return session
          ? { kind: 'signed-in', session }
          : { kind: 'unavailable' };
      }
      case 400:
        return {
          kind: 'invalid',
          errors: fieldErrors((await readJson(response)).details),
        };
      case 401:
        return { kind: 'rejected' };
      case 403:
        // Only Identity's own answer offers a new activation email. A proxy can also send a 403.
        return (await readJson(response)).code === 'ACCOUNT_NOT_ACTIVATED'
          ? { kind: 'not-activated' }
          : { kind: 'unavailable' };
      case 423:
        return { ...limited(response), kind: 'locked' };
      case 429:
        return limited(response);
      default:
        return { kind: 'unavailable' };
    }
  }
}
