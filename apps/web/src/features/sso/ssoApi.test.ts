import { expect, test, vi } from 'vitest';
import type { Exclusive } from '../sign-in/sessionKeeper';
import { createSsoApi, ssoStartHref } from './ssoApi';

const customer = { customerId: 'c-1', role: 'CUSTOMER' };
const session = { accessToken: 'jwe', expiresInSeconds: 900, customer };
const profile = {
  phone: { dialCode: '+84', number: '912345678' },
  countryOfResidence: 'VN',
  birthday: '1999-04-02',
  passportNumber: null,
};

function reply(status: number, body?: unknown) {
  return vi.fn(
    async () =>
      new Response(body === undefined ? null : JSON.stringify(body), {
        status,
      }),
  );
}

test('the Google link starts the contract operation and keeps a portal return path', () => {
  expect(ssoStartHref()).toBe('/api/auth/sso/google/authorization');
  expect(ssoStartHref('/trips?tab=past')).toBe(
    '/api/auth/sso/google/authorization?returnTo=%2Ftrips%3Ftab%3Dpast',
  );
});

test('completes the callback with the code and state Google returned', async () => {
  const send = reply(200, { status: 'AUTHENTICATED', ...session });
  const outcome = await createSsoApi(send).complete('code/1', 'st+ate');

  expect(outcome).toEqual({
    kind: 'signed-in',
    session: {
      accessToken: 'jwe',
      expiresInSeconds: 900,
      customerId: 'c-1',
      role: 'CUSTOMER',
    },
  });
  const [url, init] = send.mock.calls[0] as unknown as [string, RequestInit];
  expect(url).toBe(
    '/api/auth/sso/google/callback?code=code%2F1&state=st%2Bate',
  );
  expect(init).toMatchObject({
    method: 'GET',
    credentials: 'same-origin',
    redirect: 'error',
  });
});

test('a new Google customer must add the missing fields', async () => {
  const send = reply(200, {
    status: 'REGISTRATION_REQUIRED',
    registrationToken: 'sealed',
    missingFields: ['phone', 'countryOfResidence', 'birthday', 7],
  });
  expect(await createSsoApi(send).complete('c', 's')).toEqual({
    kind: 'registration',
    registrationToken: 'sealed',
    missingFields: ['phone', 'countryOfResidence', 'birthday'],
  });
});

test.each([
  [400, { code: 'VALIDATION_FAILED' }, 'expired'],
  [401, { code: 'UNAUTHENTICATED' }, 'denied'],
  [409, { code: 'EMAIL_TAKEN' }, 'email-taken'],
  // The contract has no other conflict here, so this page does not guess what it means.
  [409, { code: 'ACCOUNT_EXISTS' }, 'unavailable'],
  [503, { code: 'SERVICE_UNAVAILABLE' }, 'unavailable'],
  // Identity used the code, or may have.
  [200, { status: 'AUTHENTICATED' }, 'unknown'],
  [200, { status: 'REGISTRATION_REQUIRED' }, 'unknown'],
  [200, { status: 'SOMETHING_ELSE' }, 'unknown'],
  [502, undefined, 'unknown'],
  [504, { code: 'GATEWAY_TIMEOUT' }, 'unknown'],
])('callback %i %j is %s', async (status, body, kind) => {
  expect(await createSsoApi(reply(status, body)).complete('c', 's')).toEqual({
    kind,
  });
});

test('a lost answer or a timeout stays unknown and is sent once', async () => {
  for (const send of [
    vi.fn<typeof fetch>(async () => {
      throw new TypeError('offline');
    }),
    vi.fn<typeof fetch>(
      (_, init) =>
        new Promise((_resolve, reject) => {
          init!.signal!.addEventListener('abort', () =>
            reject(init!.signal!.reason as Error),
          );
        }),
    ),
  ]) {
    const api = createSsoApi(send, 20);
    expect(await api.complete('c', 's')).toEqual({ kind: 'unknown' });
    expect(send).toHaveBeenCalledTimes(1);
    expect(await api.register('t', profile)).toEqual({ kind: 'unknown' });
    expect(send).toHaveBeenCalledTimes(2);
  }
});

test('a request that could not take its turn was never sent', async () => {
  const send = vi.fn<typeof fetch>();
  const api = createSsoApi(send, 1_000, async () => {
    throw new Error('no lock');
  });
  expect(await api.complete('c', 's')).toEqual({ kind: 'unavailable' });
  expect(await api.register('t', profile)).toEqual({ kind: 'unavailable' });
  expect(send).not.toHaveBeenCalled();
});

test.each([
  ['17', { kind: 'limited', retryAfter: 17 }],
  [undefined, { kind: 'limited' }],
])(
  'a refusal with Retry-After %s says when to go on',
  async (wait, limited) => {
    const send = vi.fn<typeof fetch>(
      async () =>
        new Response('{"code":"RATE_LIMITED"}', {
          status: 429,
          headers: wait ? { 'Retry-After': wait } : {},
        }),
    );
    const api = createSsoApi(send);
    expect(await api.complete('c', 's')).toEqual(limited);
    expect(await api.register('t', profile)).toEqual(limited);
  },
);

test('leaving the page drops a request that waits its turn and stops one on its way', async () => {
  const send = reply(200, { status: 'AUTHENTICATED', ...session });
  const visit = new AbortController();
  let turn!: () => void;
  const waiting = createSsoApi(send, 1_000, async (work) => {
    await new Promise<void>((resolve) => {
      turn = resolve;
    });
    return work();
  }).complete('c', 's', visit.signal);
  visit.abort();
  turn();
  expect(await waiting).toEqual({ kind: 'unavailable' });
  expect(send).not.toHaveBeenCalled();

  const next = new AbortController();
  await createSsoApi(send).register('t', profile, next.signal);
  const [, init] = send.mock.calls[0] as unknown as [string, RequestInit];
  expect(init.signal!.aborted).toBe(false);
  next.abort();
  expect(init.signal!.aborted).toBe(true);
});

test('registration sends the token with the profile and returns the session', async () => {
  const send = reply(201, session);
  let turns = 0;
  const exclusive: Exclusive = (work) => {
    turns += 1;
    return work();
  };
  const outcome = await createSsoApi(send, 1_000, exclusive).register(
    'sealed',
    profile,
  );

  expect(outcome.kind).toBe('signed-in');
  expect(turns).toBe(1);
  const [url, init] = send.mock.calls[0] as unknown as [string, RequestInit];
  expect(url).toBe('/api/auth/sso/registrations');
  expect(init.method).toBe('POST');
  expect(JSON.parse(init.body as string)).toEqual({
    registrationToken: 'sealed',
    ...profile,
  });
});

test.each([
  [
    400,
    { details: [{ field: 'registrationToken', issue: 'x' }] },
    { kind: 'expired' },
  ],
  [
    400,
    {
      details: [
        { field: 'phone.number', issue: 'Too long' },
        { field: 'phone.number', issue: 'Second' },
        { field: 'unknown', issue: 'x' },
        'junk',
      ],
    },
    { kind: 'invalid', errors: { 'phone.number': 'Too long' } },
  ],
  [400, {}, { kind: 'invalid', errors: {} }],
  [409, { code: 'EMAIL_TAKEN' }, { kind: 'email-taken' }],
  [409, { code: 'PHONE_TAKEN' }, { kind: 'phone-taken' }],
  [409, { code: 'ACCOUNT_EXISTS' }, { kind: 'account-exists' }],
  [201, {}, { kind: 'unknown' }],
  [502, undefined, { kind: 'unknown' }],
  [504, { code: 'GATEWAY_TIMEOUT' }, { kind: 'unknown' }],
  // Identity may have created the account before any of these.
  [503, { code: 'SERVICE_UNAVAILABLE' }, { kind: 'unknown' }],
  [503, undefined, { kind: 'unknown' }],
  [401, { code: 'UNAUTHENTICATED' }, { kind: 'unknown' }],
  [500, undefined, { kind: 'unknown' }],
  // The gateway refused these before Identity saw them.
  [413, { code: 'PAYLOAD_TOO_LARGE' }, { kind: 'unavailable' }],
  [415, { code: 'UNSUPPORTED_MEDIA_TYPE' }, { kind: 'unavailable' }],
])('registration %i %j', async (status, body, outcome) => {
  expect(
    await createSsoApi(reply(status, body)).register('t', profile),
  ).toEqual(outcome);
});
