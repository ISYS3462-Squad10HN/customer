import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import type { Flow } from '../registration/registrationFlow';
import { createBookingService } from '../trips/services/bookingService';
import {
  createAuthenticatedGet,
  createSessionStore,
  isApiPath,
} from './session';
import { createSignInApi } from './signInApi';
import type { SignInApi, SignInOutcome } from './signInApi';
import { createSignInFlow } from './signInFlow';
import type { SignInState } from './signInFlow';
import { SignInForm, SignInPage, SignInView } from './SignInPage';
import {
  isSignInField,
  readSignIn,
  readSignInMethod,
  validateSignIn,
} from './signInRules';

// Synthetic values only.
const email = { email: 'synthetic_user@example.com', password: 'Synthetic1!' };
const phone = {
  phone: { dialCode: '+84', number: '900000001' },
  password: 'Synthetic1!',
};
const session = {
  accessToken: '<SYNTHETIC_JWE>',
  tokenType: 'Bearer',
  expiresInSeconds: 900,
  customer: { customerId: 'c-1', role: 'CUSTOMER', email: email.email },
};

function response(status: number, body: unknown = {}, headers = {}) {
  return new Response(JSON.stringify(body), { status, headers });
}

function apiWith(result: Response | Error) {
  const send = vi.fn<typeof fetch>(async () => {
    if (result instanceof Error) throw result;
    return result;
  });
  return { send, api: createSignInApi(send) };
}

// Refresh is covered in sessionKeeper.test.ts.
const ended = async () => 'ended' as const;

function formOf(values: Record<string, string>) {
  const form = new FormData();
  for (const [name, value] of Object.entries(values)) form.set(name, value);
  return form;
}

test('CP-LOGIN-S01: reads either identifier and keeps the password as typed', () => {
  expect(
    readSignIn(
      formOf({
        email: ' synthetic_user@example.com ',
        password: ' Synthetic1! ',
      }),
    ),
  ).toEqual({ ...email, password: ' Synthetic1! ' });
  expect(
    readSignIn(
      formOf({
        method: 'phone',
        email: 'ignored@example.com',
        'phone.dialCode': '+84 ',
        'phone.number': '900 000 001',
        password: 'Synthetic1!',
      }),
    ),
  ).toEqual(phone);
  // Countries that share a code have their own option in the list.
  expect(
    readSignIn(formOf({ method: 'phone', 'phone.dialCode': '+1 CA' })),
  ).toMatchObject({ phone: { dialCode: '+1' } });
  expect(readSignInMethod(new FormData())).toBe('email');
  expect(readSignIn(new FormData())).toEqual({ email: '', password: '' });
});

test('CP-LOGIN-S01: checks the identifier shape and asks for a password', () => {
  expect(validateSignIn(email)).toEqual({});
  expect(validateSignIn(phone)).toEqual({});
  expect(validateSignIn({ email: 'not-an-email', password: '' })).toEqual({
    email: 'Enter the email you registered with.',
    password: 'Enter your password.',
  });
  expect(
    validateSignIn({ phone: { dialCode: '84', number: '12a' }, password: 'x' }),
  ).toEqual({
    'phone.dialCode': 'Enter a country code like +247: a + and 1 to 4 digits.',
    'phone.number': 'Enter 1 to 12 digits, without the country code.',
  });
  expect(
    validateSignIn({ phone: { dialCode: '', number: '1' }, password: 'x' }),
  ).toEqual({
    'phone.dialCode': 'Choose or enter your phone’s country code.',
  });
  expect(isSignInField('password')).toBe(true);
  expect(isSignInField('passportNumber')).toBe(false);
});

test('CP-LOGIN-S01: posts the contract body and keeps only the session fields', async () => {
  const { api, send } = apiWith(response(200, session));
  await expect(api.signIn(email)).resolves.toEqual({
    kind: 'signed-in',
    session: {
      accessToken: '<SYNTHETIC_JWE>',
      expiresInSeconds: 900,
      customerId: 'c-1',
      role: 'CUSTOMER',
    },
  });
  const [path, init] = send.mock.calls[0]!;
  expect(path).toBe('/api/auth/sessions');
  expect(init?.method).toBe('POST');
  expect(init?.credentials).toBe('same-origin');
  expect(JSON.parse(String(init?.body))).toEqual(email);
});

test.each<[string, Response | Error, SignInOutcome]>([
  [
    'an unusable 200 body',
    response(200, { accessToken: '' }),
    { kind: 'unavailable' },
  ],
  [
    'a bad role',
    response(200, {
      ...session,
      customer: { customerId: 'c-1', role: 'ROOT' },
    }),
    { kind: 'unavailable' },
  ],
  [
    'field problems',
    response(400, {
      details: [
        { field: 'email', issue: 'Bad email' },
        { field: 'email', issue: 'Second' },
        { field: 'other', issue: 'x' },
        null,
      ],
    }),
    { kind: 'invalid', errors: { email: 'Bad email' } },
  ],
  ['no details', response(400, 'oops'), { kind: 'invalid', errors: {} }],
  ['wrong credentials', response(401), { kind: 'rejected' }],
  [
    'an inactive account',
    response(403, { code: 'ACCOUNT_NOT_ACTIVATED' }),
    { kind: 'not-activated' },
  ],
  ['a 403 without a body', response(403), { kind: 'unavailable' }],
  ['a 403 page', response(403, 'Blocked'), { kind: 'unavailable' }],
  [
    'another 403 code',
    response(403, { code: 'ORIGIN_NOT_ALLOWED' }),
    { kind: 'unavailable' },
  ],
  [
    'a lock',
    response(423, {}, { 'Retry-After': '600' }),
    { kind: 'locked', retryAfter: 600 },
  ],
  [
    'a lock without a time',
    response(423, {}, { 'Retry-After': 'soon' }),
    { kind: 'locked' },
  ],
  [
    'the rate limit',
    response(429, {}, { 'Retry-After': '30' }),
    { kind: 'limited', retryAfter: 30 },
  ],
  ['an outage', response(503), { kind: 'unavailable' }],
  [
    'a missing route',
    new Response('not json', { status: 404 }),
    { kind: 'unavailable' },
  ],
  ['no answer', new TypeError('offline'), { kind: 'unavailable' }],
])('CP-LOGIN-M02: maps %s', async (_, result, outcome) => {
  await expect(apiWith(result).api.signIn(email)).resolves.toEqual(outcome);
});

function flowWith(outcome: SignInOutcome) {
  const api: SignInApi = { signIn: vi.fn(async () => outcome) };
  const store = { signIn: vi.fn(), getGeneration: () => 0 };
  return { api, store, flow: createSignInFlow(api, store) };
}

test('CP-LOGIN-S01: stores the session once and ignores a second submit', async () => {
  const { api, store, flow } = flowWith({
    kind: 'signed-in',
    session: {
      accessToken: 't',
      expiresInSeconds: 1,
      customerId: 'c',
      role: 'ADMIN',
    },
  });
  const listener = vi.fn();
  const stop = flow.subscribe(listener);
  const first = flow.submit(email);
  await flow.submit(email);
  await first;
  stop();
  expect(api.signIn).toHaveBeenCalledTimes(1);
  expect(store.signIn).toHaveBeenCalledTimes(1);
  expect(flow.getState()).toEqual({ status: 'signed-in' });
  expect(listener).toHaveBeenCalledTimes(2);
});

test('CP-LOGIN-S01: shows local errors without calling Identity', async () => {
  const { api, flow } = flowWith({ kind: 'rejected' });
  await flow.submit({ email: '', password: '' });
  expect(api.signIn).not.toHaveBeenCalled();
  expect(flow.getState()).toMatchObject({ status: 'editing' });
});

test.each<[SignInOutcome, string | undefined]>([
  [{ kind: 'rejected' }, 'The email, phone number or password is incorrect.'],
  [
    { kind: 'not-activated' },
    'Activate your account first, using the link in your activation email.',
  ],
  [
    { kind: 'locked', retryAfter: 600 },
    'Too many failed attempts. Try again in 10 minutes, or reset your password to unlock your account now.',
  ],
  [
    { kind: 'locked', retryAfter: 30 },
    'Too many failed attempts. Try again in 1 minute, or reset your password to unlock your account now.',
  ],
  [
    { kind: 'locked' },
    'Too many failed attempts. Try again in 15 minutes, or reset your password to unlock your account now.',
  ],
  [
    { kind: 'limited', retryAfter: 1 },
    'Too many attempts. Try again in 1 second.',
  ],
  [
    { kind: 'limited', retryAfter: 5 },
    'Too many attempts. Try again in 5 seconds.',
  ],
  [{ kind: 'limited' }, 'Too many attempts. Wait a minute, then try again.'],
  [
    { kind: 'unavailable' },
    'Sign-in is temporarily unavailable. Try again shortly.',
  ],
  [{ kind: 'invalid', errors: {} }, 'Check your details and try again.'],
  [{ kind: 'invalid', errors: { password: 'Required' } }, undefined],
])(
  'CP-LOGIN-M02: explains %j without saying which part was wrong',
  async (outcome, message) => {
    const { flow, store } = flowWith(outcome);
    await flow.submit(email);
    expect(flow.getState()).toMatchObject({ status: 'editing', message });
    expect(store.signIn).not.toHaveBeenCalled();
  },
);

test('keeps the token in memory until it expires or the customer signs out', () => {
  let time = 1_000;
  const store = createSessionStore(() => time);
  const listener = vi.fn();
  const stop = store.subscribe(listener);
  expect(store.getSession()).toEqual({ status: 'signed-out' });
  expect(store.getAccessToken()).toBeUndefined();

  store.signIn({
    accessToken: 't',
    expiresInSeconds: 60,
    customerId: 'c',
    role: 'ADMIN',
  });
  expect(store.getSession()).toEqual({
    status: 'signed-in',
    admin: true,
    premium: false,
  });
  expect(store.getAccessToken()).toBe('t');
  time += 60_000;
  expect(store.getAccessToken()).toBeUndefined();

  store.signIn({
    accessToken: 'u',
    expiresInSeconds: 60,
    customerId: 'c',
    role: 'CUSTOMER',
  });
  expect(store.getSession()).toMatchObject({ admin: false });
  store.signOut();
  expect(store.getSession()).toEqual({ status: 'signed-out' });
  expect(store.getAccessToken()).toBeUndefined();
  stop();
  store.signOut();
  expect(listener).toHaveBeenCalledTimes(3);
});

function still<State>(state: State): Flow<State> {
  return { getState: () => state, subscribe: () => () => undefined };
}

function view(state: SignInState) {
  return renderToStaticMarkup(
    <SignInView flow={{ ...still(state), submit: vi.fn(), cancel: vi.fn() }} />,
  );
}

test('CP-LOGIN-S01: offers email first, a recovery link and the way to register', () => {
  vi.stubEnv('VITE_PASSWORD_RESET', 'true');
  const markup = renderToStaticMarkup(<SignInPage />);
  expect(markup).toContain('<h1>Sign in</h1>');
  expect(markup).toContain('name="method" checked="" value="email"');
  expect(markup).toContain('type="email" autoComplete="username"');
  expect(markup).toContain('autoComplete="current-password"');
  expect(markup).not.toContain('name="phone.number"');
  expect(markup).toContain('href="/forgot-password"');
  expect(markup).toContain(
    'New to RoomScanner? <a href="/register">Create an account</a>',
  );
  vi.unstubAllEnvs();
});

test('hides the recovery link until password reset is enabled for the build', () => {
  vi.stubEnv('VITE_PASSWORD_RESET', '');
  const markup = renderToStaticMarkup(<SignInPage />);
  expect(markup).not.toContain('/forgot-password');
  expect(markup).toContain('autoComplete="current-password"');
  vi.unstubAllEnvs();
});

test('CP-LOGIN-M02: links a field error and shows the shared message', () => {
  const markup = view({
    status: 'editing',
    errors: { email: 'Bad email' },
    message: 'The email, phone number or password is incorrect.',
  });
  const id = /<p class="registration__error" id="([^"]+)">Bad email/.exec(
    markup,
  )?.[1];
  expect(id).toBeTruthy();
  expect(markup).toContain(`aria-describedby="${id}"`);
  expect(markup).toContain(
    'role="alert">The email, phone number or password is incorrect.',
  );
});

test('keeps focus on the pending button and confirms success', () => {
  const pending = view({ status: 'submitting' });
  expect(pending).toContain('aria-disabled="true"');
  expect(pending).toContain('Signing in…');
  expect(pending).toContain('class="rs-pending-label" data-pending="true"');
  expect(pending).toContain(
    '</form><span class="rs-visually-hidden" role="status">',
  );
  expect(pending).not.toContain('rs-skeleton');
  expect(pending).toContain('Signing you in.');
  expect(view({ status: 'signed-in' })).toContain('<h1>Signed in</h1>');
});

test('CP-LOGIN-S01: swaps the email field for an international phone number', () => {
  const markup = renderToStaticMarkup(
    <SignInForm
      state={{ status: 'editing', errors: {} }}
      onSubmit={vi.fn()}
      defaultMethod="phone"
    />,
  );
  expect(markup).toContain('name="method" checked="" value="phone"');
  expect(markup).toContain('autoComplete="tel-country-code"');
  expect(markup).toContain('autoComplete="tel-national"');
  expect(markup).not.toContain('name="email"');
});

test('gives each sign-in its own key and sends the bearer token until it expires', async () => {
  let time = 0;
  const store = createSessionStore(() => time);
  expect(store.getSessionKey()).toBeUndefined();
  const send = vi.fn<typeof fetch>(async () => new Response('{}'));
  const get = createAuthenticatedGet(store, ended, send);
  const signal = new AbortController().signal;

  expect((await get('/api/bookings', signal)).status).toBe(401);
  expect(send).not.toHaveBeenCalled();

  store.signIn({
    accessToken: 't',
    expiresInSeconds: 60,
    customerId: 'c',
    role: 'CUSTOMER',
  });
  const first = store.getSessionKey();
  await get('/api/bookings', signal);
  const [path, init] = send.mock.calls[0]!;
  expect(path).toBe('/api/bookings');
  expect(init).toMatchObject({
    headers: { Accept: 'application/json', Authorization: 'Bearer t' },
    credentials: 'same-origin',
    cache: 'no-store',
    redirect: 'error',
  });
  expect(init?.signal?.aborted).toBe(false);
  store.signIn({
    accessToken: 'u',
    expiresInSeconds: 60,
    customerId: 'c',
    role: 'CUSTOMER',
  });
  expect(store.getSessionKey()).not.toBe(first);

  time = 60_000;
  expect((await get('/api/bookings', signal)).status).toBe(401);
  expect(send).toHaveBeenCalledTimes(1);
  store.signOut();
  expect(store.getSessionKey()).toBeUndefined();
});

const signedIn = {
  accessToken: 't',
  expiresInSeconds: 60,
  customerId: 'c',
  role: 'CUSTOMER' as const,
};

test.each([
  ['/api/bookings?group=UPCOMING', true],
  ['/api/bookings/%2e%2e/x', true],
  ['/api/../auth/sessions', false],
  ['/api/%2e%2e/admin', false],
  ['/apix', false],
  ['/api', false],
  ['//evil.example/api/x', false],
  ['https://evil.example/api/x', false],
  ['/api/\\evil.example', false],
  ['/api/a b', false],
])('sends the bearer token only to same-origin API paths: %s', (path, ok) => {
  expect(isApiPath(path)).toBe(ok);
});

test('refuses a foreign URL before attaching the token', async () => {
  const store = createSessionStore();
  store.signIn(signedIn);
  const send = vi.fn<typeof fetch>();
  const get = createAuthenticatedGet(store, ended, send);
  await expect(
    get('https://evil.example/api/x', new AbortController().signal),
  ).rejects.toThrow(TypeError);
  expect(send).not.toHaveBeenCalled();
});

test('ends a request at the timeout or when the caller cancels', async () => {
  vi.useFakeTimers();
  try {
    const store = createSessionStore();
    store.signIn(signedIn);
    let seen: AbortSignal | undefined;
    const send = vi.fn<typeof fetch>(
      (_, init) =>
        new Promise((_, reject) => {
          seen = init!.signal!;
          seen.addEventListener('abort', () => reject(seen!.reason));
        }),
    );
    const get = createAuthenticatedGet(store, ended, send, 1_000);
    const timed = get('/api/bookings', new AbortController().signal);
    const expectTimed = expect(timed).rejects.toBeDefined();
    await vi.advanceTimersByTimeAsync(1_000);
    await expectTimed;
    expect(seen?.aborted).toBe(true);

    const caller = new AbortController();
    const cancelled = get('/api/bookings', caller.signal);
    caller.abort();
    await expect(cancelled).rejects.toBeDefined();
  } finally {
    vi.useRealTimers();
  }
});

test('Trips turns a refused redirect or timeout into a caught read error', async () => {
  const store = createSessionStore();
  store.signIn(signedIn);
  const send = vi.fn<typeof fetch>(async () => {
    throw new TypeError('redirect mode is set to error');
  });
  const bookings = createBookingService(
    createAuthenticatedGet(store, ended, send),
  );
  await expect(
    bookings.list({
      group: 'PAST',
      cursor: null,
      limit: 10,
      signal: new AbortController().signal,
    }),
  ).rejects.toMatchObject({ kind: 'unavailable' });
});

function held() {
  const resolvers: ((outcome: SignInOutcome) => void)[] = [];
  const signals: AbortSignal[] = [];
  const api: SignInApi = {
    signIn: vi.fn(
      (_input, signal) =>
        new Promise<SignInOutcome>((resolve) => {
          resolvers.push(resolve);
          signals.push(signal!);
        }),
    ),
  };
  return { api, resolvers, signals };
}

const sessionA: SignInOutcome = {
  kind: 'signed-in',
  session: { ...signedIn, accessToken: 'A', customerId: 'a' },
};

test('a held login A cannot replace a newer login B', async () => {
  const store = createSessionStore();
  const { api, resolvers } = held();
  const first = createSignInFlow(api, store);
  const attempt = first.submit(email);

  store.signIn({ ...signedIn, accessToken: 'B', customerId: 'b' });
  resolvers[0]!(sessionA);
  await attempt;

  expect(store.getAccessToken()).toBe('B');
  expect(first.getState()).toEqual({ status: 'editing', errors: {} });
});

test('a sign-out while A is pending keeps the customer signed out', async () => {
  const store = createSessionStore();
  const { api, resolvers } = held();
  const flow = createSignInFlow(api, store);
  const attempt = flow.submit(email);
  store.signOut();
  resolvers[0]!(sessionA);
  await attempt;
  expect(store.getSession()).toEqual({ status: 'signed-out' });
});

test('leaving the page cancels the request and ignores its answer', async () => {
  const store = createSessionStore();
  const { api, resolvers, signals } = held();
  const flow = createSignInFlow(api, store);
  flow.cancel();
  const attempt = flow.submit(email);
  flow.cancel();
  expect(signals[0]!.aborted).toBe(true);
  resolvers[0]!(sessionA);
  await attempt;
  expect(store.getSession()).toEqual({ status: 'signed-out' });
  expect(flow.getState()).toEqual({ status: 'editing', errors: {} });
});

test('passes the caller signal through to the sign-in request', async () => {
  const { api, send } = apiWith(response(401));
  const caller = new AbortController();
  await api.signIn(email, caller.signal);
  caller.abort();
  expect(send.mock.calls[0]![1]?.signal?.aborted).toBe(true);
});

test('offers a way back to Search from sign-in', () => {
  expect(renderToStaticMarkup(<SignInPage />)).toContain(
    '<a href="/search">Continue browsing stays</a>',
  );
});
