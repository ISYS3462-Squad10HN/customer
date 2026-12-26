// @vitest-environment jsdom
import { afterEach, expect, test, vi } from 'vitest';
import {
  createAuthenticatedGet,
  createSessionStore,
  sessionHint,
  sessionHintKey,
} from './session';
import { createSessionApi } from './sessionApi';
import type { RefreshResult, SessionApi } from './sessionApi';
import { acrossTabs, createSessionKeeper } from './sessionKeeper';
import type { Exclusive } from './sessionKeeper';
import { createSignInApi } from './signInApi';

// Synthetic tokens and fixture transport only.
const customer = (accessToken: string, customerId = 'c') => ({
  accessToken,
  expiresInSeconds: 60,
  customerId,
  role: 'CUSTOMER' as const,
});
const refreshed = (token: string, id?: string): RefreshResult => ({
  kind: 'refreshed',
  session: customer(token, id),
});

/** One request at a time, as Web Locks gives to every tab of the browser. */
function queue(): Exclusive {
  let last: Promise<unknown> = Promise.resolve();
  return (work) => {
    const next = last.then(work);
    last = next.catch(() => undefined);
    return next;
  };
}

function setup() {
  let time = 0;
  const store = createSessionStore(() => time, sessionHint);
  const api = {
    refresh: vi.fn<SessionApi['refresh']>(async () => refreshed('next')),
    signOut: vi.fn<SessionApi['signOut']>(async () => 'done'),
  };
  const exclusive = queue();
  const keeper = createSessionKeeper(store, api, sessionHint, exclusive);
  return {
    store,
    api,
    keeper,
    exclusive,
    expire: () => {
      time += 60_000;
    },
  };
}

afterEach(() => {
  vi.unstubAllGlobals();
  localStorage.clear();
});

test('CP-LOGIN-U02: a guest page load makes no session request', async () => {
  const { store, api, keeper } = setup();
  await keeper.restore();
  expect(api.refresh).not.toHaveBeenCalled();
  expect(store.getSession()).toEqual({ status: 'signed-out' });
});

test('CP-LOGIN-U02: a returning customer starts unchecked, never as a guest', async () => {
  sessionHint.remember();
  const { store, api, keeper } = setup();
  expect(store.getSession()).toEqual({ status: 'checking' });
  // Another tab signs out before this page asks.
  sessionHint.forget();
  await keeper.restore();
  expect(store.getSession()).toEqual({ status: 'signed-out' });
  expect(api.refresh).not.toHaveBeenCalled();
});

test('CP-LOGIN-U02: a reload restores the session from the cookie', async () => {
  setup().store.signIn(customer('before-reload'));
  const { store, api, keeper } = setup();
  const restoring = keeper.restore();
  await keeper.restore();
  expect(store.getSession()).toEqual({ status: 'checking' });
  await restoring;
  expect(api.refresh).toHaveBeenCalledTimes(1);
  expect(store.getSession().status).toBe('signed-in');
  expect(store.getAccessToken()).toBe('next');
  await keeper.restore();
  expect(api.refresh).toHaveBeenCalledTimes(1);
});

test('an outage during the check can be retried, and a refusal ends as a guest', async () => {
  sessionHint.remember();
  const { store, api, keeper } = setup();
  api.refresh.mockResolvedValueOnce({ kind: 'unavailable' });
  await keeper.restore();
  expect(store.getSession()).toEqual({ status: 'unavailable' });
  expect(sessionHint.exists()).toBe(true);

  api.refresh.mockResolvedValueOnce({ kind: 'ended' });
  await keeper.restore();
  expect(store.getSession()).toEqual({ status: 'signed-out' });
  expect(sessionHint.exists()).toBe(false);
});

test('only a marker is stored, never a token or customer ID', () => {
  setup().store.signIn(customer('secret-token', 'customer-id'));
  expect({ ...localStorage }).toEqual({ [sessionHintKey]: '1' });
});

test('a browser that blocks storage can still sign in', () => {
  vi.stubGlobal('localStorage', undefined);
  const { store } = setup();
  store.signIn(customer('t'));
  expect(store.getAccessToken()).toBe('t');
  expect(sessionHint.exists()).toBe(false);
});

test('a refresh keeps the session key and object, so open pages stay', async () => {
  const { store, keeper, expire } = setup();
  store.signIn(customer('old'));
  const key = store.getSessionKey();
  const session = store.getSession();
  expire();
  await expect(
    Promise.all([keeper.refresh(), keeper.refresh()]),
  ).resolves.toEqual(['refreshed', 'refreshed']);
  expect(store.getAccessToken()).toBe('next');
  expect(store.getSessionKey()).toBe(key);
  expect(store.getSession()).toBe(session);
});

test('a role change reaches the portal without a new key', async () => {
  const { store, api, keeper } = setup();
  store.signIn(customer('old'));
  const key = store.getSessionKey();
  api.refresh.mockResolvedValueOnce({
    kind: 'refreshed',
    session: { ...customer('next'), role: 'ADMIN' },
  });
  await keeper.refresh();
  expect(store.getSession()).toMatchObject({ admin: true });
  expect(store.getSessionKey()).toBe(key);
});

const signal = () => new AbortController().signal;

test('CP-LOGIN-U02: an expired token is replaced before the request', async () => {
  const { store, keeper, expire } = setup();
  store.signIn(customer('old'));
  expire();
  const send = vi.fn<typeof fetch>(async () => new Response('{}'));
  const get = createAuthenticatedGet(store, keeper.refresh, send);
  expect((await get('/api/bookings', signal())).status).toBe(200);
  expect(send).toHaveBeenCalledTimes(1);
  expect(send.mock.calls[0]![1]?.headers).toMatchObject({
    Authorization: 'Bearer next',
  });
});

test('a refused token is refreshed once for requests made together', async () => {
  const { store, api, keeper } = setup();
  store.signIn(customer('old'));
  const send = vi.fn<typeof fetch>(async (_, init) =>
    new Headers(init?.headers).get('Authorization') === 'Bearer next'
      ? new Response('{}')
      : new Response(null, { status: 401 }),
  );
  const get = createAuthenticatedGet(store, keeper.refresh, send);
  const answers = await Promise.all([
    get('/api/bookings', signal()),
    get('/api/bookings?group=PAST', signal()),
  ]);
  expect(answers.map((answer) => answer.status)).toEqual([200, 200]);
  expect(api.refresh).toHaveBeenCalledTimes(1);

  // A request whose refused token was replaced meanwhile uses the new one.
  send.mockImplementationOnce(async () => {
    store.renew(customer('newer'));
    return new Response(null, { status: 401 });
  });
  send.mockImplementationOnce(async () => new Response('{}'));
  expect((await get('/api/bookings', signal())).status).toBe(200);
  expect(api.refresh).toHaveBeenCalledTimes(1);
});

test('a refresh outage is 503 and keeps the session; a refusal is 401 and ends it', async () => {
  const { store, api, keeper, expire } = setup();
  store.signIn(customer('old'));
  expire();
  const send = vi.fn<typeof fetch>();
  const get = createAuthenticatedGet(store, keeper.refresh, send);

  api.refresh.mockResolvedValueOnce({ kind: 'unavailable' });
  expect((await get('/api/bookings', signal())).status).toBe(503);
  expect(store.getSession().status).toBe('signed-in');

  api.refresh.mockResolvedValueOnce({ kind: 'ended' });
  expect((await get('/api/bookings', signal())).status).toBe(401);
  expect(store.getSession()).toEqual({ status: 'signed-out' });
  expect(send).not.toHaveBeenCalled();
});

test('a refresh refused by the rate limit is 429 with the wait, and works afterwards', async () => {
  const { store, api, keeper, expire } = setup();
  store.signIn(customer('old'));
  expire();
  const send = vi.fn<typeof fetch>(async () => new Response('{}'));
  const get = createAuthenticatedGet(store, keeper.refresh, send);

  api.refresh.mockResolvedValueOnce({ kind: 'limited', retryAfter: 30 });
  const refused = await get('/api/bookings', signal());
  expect(refused.status).toBe(429);
  expect(refused.headers.get('Retry-After')).toBe('30');
  api.refresh.mockResolvedValueOnce({ kind: 'limited' });
  expect(
    (await get('/api/bookings', signal())).headers.has('Retry-After'),
  ).toBe(false);
  expect(store.getSession().status).toBe('signed-in');
  expect(send).not.toHaveBeenCalled();

  expect((await get('/api/bookings', signal())).status).toBe(200);
  expect(store.getAccessToken()).toBe('next');
});

test('a page load refused by the rate limit keeps the session for a later check', async () => {
  sessionHint.remember();
  const { store, api, keeper } = setup();
  api.refresh.mockResolvedValueOnce({ kind: 'limited', retryAfter: 30 });
  await keeper.restore();
  expect(store.getSession()).toEqual({ status: 'unavailable', retryAfter: 30 });
  expect(sessionHint.exists()).toBe(true);

  await keeper.restore();
  expect(store.getSession().status).toBe('signed-in');
});

test('a lost cookie replacement is not sent again, and the next check ends the session', async () => {
  sessionHint.remember();
  const store = createSessionStore(undefined, sessionHint);
  const send = vi
    .fn<typeof fetch>()
    .mockRejectedValueOnce(new TypeError('lost'));
  const keeper = createSessionKeeper(
    store,
    createSessionApi(send),
    sessionHint,
    queue(),
  );
  await keeper.restore();
  // Identity may have replaced the cookie, or may never have seen the request.
  expect(store.getSession()).toEqual({ status: 'unavailable' });
  expect(sessionHint.exists()).toBe(true);
  expect(send).toHaveBeenCalledTimes(1);

  // It had, so the old cookie is refused when the customer asks for another check.
  send.mockResolvedValueOnce(new Response(null, { status: 401 }));
  await keeper.restore();
  expect(store.getSession()).toEqual({ status: 'signed-out' });
  expect(send).toHaveBeenCalledTimes(2);
});

test('CP-LOGIN-M03: sign-out passes on the wait at each step and keeps the session', async () => {
  const { store, api, keeper, expire } = setup();
  store.signIn(customer('old'));
  const limited = { kind: 'limited', retryAfter: 9 } as const;

  api.signOut.mockResolvedValueOnce(limited);
  await expect(keeper.signOut()).resolves.toEqual(limited);
  expect(api.refresh).not.toHaveBeenCalled();

  expire();
  api.refresh.mockResolvedValueOnce(limited);
  await expect(keeper.signOut()).resolves.toEqual(limited);
  expect(api.signOut).toHaveBeenCalledTimes(1);

  expect(store.getSession().status).toBe('signed-in');
  expect(sessionHint.exists()).toBe(true);
  await expect(keeper.signOut()).resolves.toBe(true);
});

test("another customer's answer never reaches a page opened before the change", async () => {
  const { store, api, keeper, expire } = setup();
  store.signIn(customer('old', 'a'));
  const key = store.getSessionKey();
  expire();
  // Another tab signed in as b, so the shared cookie now belongs to b.
  api.refresh.mockResolvedValueOnce(refreshed('for-b', 'b'));
  const send = vi.fn<typeof fetch>();
  const get = createAuthenticatedGet(store, keeper.refresh, send);
  await expect(get('/api/bookings', signal())).rejects.toThrow(
    'The session changed',
  );
  expect(send).not.toHaveBeenCalled();
  expect(store.getSessionKey()).not.toBe(key);
});

test.each([
  { change: 'a sign-out', path: 'first answer', retried: false },
  { change: 'an account switch', path: 'first answer', retried: false },
  { change: 'a sign-out', path: 'retried answer', retried: true },
  { change: 'an account switch', path: 'retried answer', retried: true },
])(
  'CP-LOGIN-U02: $change discards the $path that arrives after it',
  async ({ change, retried }) => {
    const { store, api, keeper } = setup();
    store.signIn(customer('for-a', 'a'));
    api.refresh.mockResolvedValueOnce(refreshed('for-a-again', 'a'));
    const send = vi.fn<typeof fetch>();
    if (retried) {
      send.mockResolvedValueOnce(new Response(null, { status: 401 }));
    }
    let answer!: (response: Response) => void;
    send.mockReturnValueOnce(
      new Promise((resolve) => {
        answer = resolve;
      }),
    );
    const get = createAuthenticatedGet(store, keeper.refresh, send);
    const reading = get('/api/bookings', signal());
    const outcome = expect(reading).rejects.toMatchObject({
      name: 'AbortError',
    });
    await vi.waitFor(() => expect(send).toHaveBeenCalledTimes(retried ? 2 : 1));

    if (change === 'a sign-out') store.signOut();
    else store.signIn(customer('for-b', 'b'));
    answer(new Response('{"owner":"a"}'));
    await outcome;
    expect(send).toHaveBeenCalledTimes(retried ? 2 : 1);
    expect(api.refresh).toHaveBeenCalledTimes(retried ? 1 : 0);
  },
);

test('a cancelled request stops waiting but the refresh completes', async () => {
  const { store, api, keeper, expire } = setup();
  store.signIn(customer('old'));
  expire();
  let answer!: (result: RefreshResult) => void;
  api.refresh.mockReturnValueOnce(
    new Promise((resolve) => {
      answer = resolve;
    }),
  );
  const get = createAuthenticatedGet(store, keeper.refresh, vi.fn());
  const caller = new AbortController();
  const reading = get('/api/bookings', caller.signal);
  caller.abort();
  await expect(reading).rejects.toBeDefined();
  await expect(get('/api/bookings', caller.signal)).rejects.toBeDefined();

  const finished = keeper.refresh();
  answer(refreshed('next'));
  await finished;
  expect(store.getAccessToken()).toBe('next');
});

test('CP-LOGIN-M03: signs out locally only after Identity confirms', async () => {
  const { store, api, keeper } = setup();
  store.signIn(customer('old'));
  api.signOut.mockResolvedValueOnce('unavailable');
  await expect(keeper.signOut()).resolves.toBe(false);
  expect(store.getSession().status).toBe('signed-in');

  await expect(keeper.signOut()).resolves.toBe(true);
  expect(api.signOut).toHaveBeenLastCalledWith('old');
  expect(store.getSession()).toEqual({ status: 'signed-out' });
  expect(sessionHint.exists()).toBe(false);
  expect(api.refresh).not.toHaveBeenCalled();
});

test('CP-LOGIN-M03: an expired access token is replaced so the session can be revoked', async () => {
  const { store, api, keeper, expire } = setup();
  store.signIn(customer('old'));
  expire();
  await expect(keeper.signOut()).resolves.toBe(true);
  expect(api.signOut.mock.calls).toEqual([['next']]);

  store.signIn(customer('old'));
  api.signOut.mockResolvedValueOnce('refused');
  await expect(keeper.signOut()).resolves.toBe(true);
  expect(api.signOut.mock.calls.slice(1)).toEqual([['old'], ['next']]);
});

test('sign-out treats a session that is already over as done, and an unknown state as failed', async () => {
  const { store, api, keeper, expire } = setup();
  store.signIn(customer('old'));
  expire();
  api.refresh.mockResolvedValueOnce({ kind: 'unavailable' });
  await expect(keeper.signOut()).resolves.toBe(false);

  api.signOut.mockResolvedValueOnce('refused');
  await expect(keeper.signOut()).resolves.toBe(false);
  expect(store.getSession().status).toBe('signed-in');

  expire();
  api.refresh.mockResolvedValueOnce({ kind: 'ended' });
  await expect(keeper.signOut()).resolves.toBe(true);
  expect(store.getSession()).toEqual({ status: 'signed-out' });
});

// Synthetic gateway failures. Whatever the reason, sign-out is only confirmed by Identity.
test.each([
  [429, 'revocation'],
  [504, 'revocation'],
  [429, 'refresh'],
  [504, 'refresh'],
] as const)(
  'CP-LOGIN-M03: HTTP %i during %s cannot confirm sign-out',
  async (status, operation) => {
    const expired = operation === 'refresh';
    const { store, expire } = setup();
    store.signIn(customer('current'));
    if (expired) expire();
    const send = vi.fn<typeof fetch>(
      async () =>
        new Response(null, {
          status,
          headers: status === 429 ? { 'Retry-After': '17' } : {},
        }),
    );
    const keeper = createSessionKeeper(
      store,
      createSessionApi(send),
      sessionHint,
      queue(),
    );

    await expect(keeper.signOut()).resolves.toEqual(
      status === 429 ? { kind: 'limited', retryAfter: 17 } : false,
    );
    expect(send.mock.calls.map(([path]) => path)).toEqual([
      expired ? '/api/auth/tokens/refresh' : '/api/auth/sessions/current',
    ]);
    expect(store.getSession().status).toBe('signed-in');
    expect(sessionHint.exists()).toBe(true);
  },
);

test('sign-out cannot refresh a shared cookie without a current session', async () => {
  const { api, keeper } = setup();
  await expect(keeper.signOut()).resolves.toBe(false);
  expect(api.refresh).not.toHaveBeenCalled();
  expect(api.signOut).not.toHaveBeenCalled();
});

test('a queued sign-out cannot start against a replacement session', async () => {
  const { store, api, keeper } = setup();
  store.signIn(customer('old'));
  const leaving = keeper.signOut();
  // Even the same customer signing in again starts a different session.
  store.signIn(customer('new'));
  await expect(leaving).resolves.toBe(false);
  expect(api.signOut).not.toHaveBeenCalled();
  expect(api.refresh).not.toHaveBeenCalled();
  expect(store.getAccessToken()).toBe('new');
});

test('a refusal for a previous account cannot trigger a refresh for its replacement', async () => {
  const { store, api, keeper } = setup();
  store.signIn(customer('old', 'a'));
  api.signOut.mockImplementationOnce(async () => {
    store.signIn(customer('new', 'b'));
    return 'refused';
  });
  await expect(keeper.signOut()).resolves.toBe(false);
  expect(api.refresh).not.toHaveBeenCalled();
  expect(api.signOut).toHaveBeenCalledTimes(1);
  expect(store.getCustomerId()).toBe('b');
});

test.each([refreshed('late', 'a'), { kind: 'ended' } as const])(
  'sign-out discards a late $kind result after an account switch',
  async (result) => {
    const { store, api, keeper, expire } = setup();
    store.signIn(customer('old', 'a'));
    expire();
    api.refresh.mockImplementationOnce(async () => {
      store.signIn(customer('new', 'b'));
      return result;
    });
    await expect(keeper.signOut()).resolves.toBe(false);
    expect(api.signOut).not.toHaveBeenCalled();
    expect(store.getCustomerId()).toBe('b');
    expect(store.getAccessToken()).toBe('new');
    expect(sessionHint.exists()).toBe(true);
  },
);

test('sign-out cannot revoke a different customer returned by the shared refresh cookie', async () => {
  const { store, api, keeper, expire } = setup();
  store.signIn(customer('old', 'a'));
  expire();
  api.refresh.mockResolvedValueOnce(refreshed('other', 'b'));
  await expect(keeper.signOut()).resolves.toBe(false);
  expect(api.signOut).not.toHaveBeenCalled();
  expect(store.getCustomerId()).toBe('b');
  expect(sessionHint.exists()).toBe(true);
});

test('a refresh that waited for a sign-out does nothing', async () => {
  const { store, api, keeper } = setup();
  store.signIn(customer('old'));
  const leaving = keeper.signOut();
  await expect(keeper.refresh()).resolves.toBe('ended');
  await expect(leaving).resolves.toBe(true);
  expect(api.refresh).not.toHaveBeenCalled();
  expect(store.getSession()).toEqual({ status: 'signed-out' });
});

test('a sign-out in another tab discards a refresh in progress', async () => {
  const { store, api, keeper } = setup();
  store.signIn(customer('old'));
  api.refresh.mockImplementationOnce(async () => {
    store.signOut();
    return refreshed('late');
  });
  await expect(keeper.refresh()).resolves.toBe('ended');
  expect(store.getAccessToken()).toBeUndefined();
});

test('a failed lock is an outage, not a sign-out', async () => {
  const { store, api } = setup();
  store.signIn(customer('old'));
  const keeper = createSessionKeeper(store, api, sessionHint, () =>
    Promise.reject(new Error('synthetic lock failure')),
  );
  await expect(keeper.refresh()).resolves.toBe('unavailable');
  await expect(keeper.signOut()).resolves.toBe(false);
  expect(store.getSession().status).toBe('signed-in');
});

test('follows a sign-out in another tab and one missed by a page kept for Back', () => {
  const { store, keeper } = setup();
  const stop = keeper.watch();
  const storage = (init: StorageEventInit) =>
    window.dispatchEvent(new StorageEvent('storage', init));
  const shown = (persisted: boolean) =>
    window.dispatchEvent(
      Object.assign(new Event('pageshow'), { persisted }) as Event,
    );

  store.signIn(customer('t'));
  storage({ key: 'other', newValue: null });
  storage({ key: sessionHintKey, newValue: '1' });
  shown(true);
  expect(store.getSession().status).toBe('signed-in');
  storage({ key: sessionHintKey, newValue: null });
  expect(store.getSession().status).toBe('signed-out');

  store.signIn(customer('t'));
  localStorage.clear();
  shown(false);
  expect(store.getSession().status).toBe('signed-in');
  shown(true);
  expect(store.getSession().status).toBe('signed-out');

  store.signIn(customer('t'));
  stop();
  storage({ key: null, newValue: null });
  expect(store.getSession().status).toBe('signed-in');
});

test('uses a browser lock when there is one', async () => {
  await expect(acrossTabs(async () => 'direct')).resolves.toBe('direct');
  const request = vi.fn((_name: string, work: () => unknown) => work());
  vi.stubGlobal('navigator', { locks: { request } });
  await expect(acrossTabs(async () => 'locked')).resolves.toBe('locked');
  expect(request.mock.calls[0]![0]).toBe('roomscanner:session');
});

test('a sign-in waits for a refresh, and one abandoned meanwhile is never sent', async () => {
  const exclusive = queue();
  let release!: () => void;
  const busy = exclusive(
    () =>
      new Promise<void>((resolve) => {
        release = resolve;
      }),
  );
  const send = vi.fn<typeof fetch>(async () => new Response('{}'));
  const api = createSignInApi(send, undefined, exclusive);
  const input = { email: 'synthetic_user@example.com', password: 'x' };
  const page = new AbortController();
  const abandoned = api.signIn(input, page.signal);
  const wanted = api.signIn(input);
  page.abort();
  await Promise.resolve();
  expect(send).not.toHaveBeenCalled();
  release();
  await busy;
  await expect(abandoned).resolves.toEqual({ kind: 'unavailable' });
  await wanted;
  expect(send).toHaveBeenCalledTimes(1);
});

const result = {
  accessToken: 't',
  tokenType: 'Bearer',
  expiresInSeconds: 60,
  customer: { customerId: 'c', role: 'CUSTOMER', email: 'a@example.com' },
};

test.each<[string, () => Response, RefreshResult]>([
  ['a new session', () => Response.json(result), refreshed('t')],
  [
    'a refused cookie',
    () => new Response(null, { status: 401 }),
    { kind: 'ended' },
  ],
  [
    'an outage',
    () => new Response(null, { status: 503 }),
    { kind: 'unavailable' },
  ],
  ['an unusable body', () => Response.json({}), { kind: 'unavailable' }],
  [
    'a lost connection behind a proxy',
    () => new Response(null, { status: 502 }),
    { kind: 'unavailable' },
  ],
  [
    'a rate limit',
    () => new Response(null, { status: 429, headers: { 'Retry-After': '7' } }),
    { kind: 'limited', retryAfter: 7 },
  ],
  [
    'no answer',
    () => {
      throw new TypeError('offline');
    },
    { kind: 'unavailable' },
  ],
])('refreshSession: maps %s', async (_, answer, outcome) => {
  const send = vi.fn<typeof fetch>(async () => answer());
  await expect(createSessionApi(send).refresh()).resolves.toEqual(outcome);
  expect(send.mock.calls[0]![0]).toBe('/api/auth/tokens/refresh');
  expect(send.mock.calls[0]![1]).toMatchObject({
    method: 'POST',
    credentials: 'same-origin',
    cache: 'no-store',
    redirect: 'error',
    keepalive: true,
  });
});

test.each([
  [204, 'done'],
  [401, 'refused'],
  [503, 'unavailable'],
])('revokeCurrentSession: maps %i to %s', async (status, outcome) => {
  const send = vi.fn<typeof fetch>(async () => new Response(null, { status }));
  await expect(createSessionApi(send).signOut('t')).resolves.toBe(outcome);
  expect(send.mock.calls[0]![0]).toBe('/api/auth/sessions/current');
  expect(send.mock.calls[0]![1]).toMatchObject({
    method: 'DELETE',
    headers: { Authorization: 'Bearer t' },
  });
});

test('revokeCurrentSession: a rate limit says when to try again', async () => {
  const send = vi.fn<typeof fetch>(
    async () =>
      new Response(null, { status: 429, headers: { 'Retry-After': '7' } }),
  );
  await expect(createSessionApi(send).signOut('t')).resolves.toEqual({
    kind: 'limited',
    retryAfter: 7,
  });
  expect(send).toHaveBeenCalledTimes(1);
});
