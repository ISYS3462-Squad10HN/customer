// @vitest-environment jsdom
import { afterEach, expect, test, vi } from 'vitest';
import { authenticatedApi } from '../../shared/http';
import { createSessionStore } from './session';

// Synthetic tokens and fixture transport only.
const customer = (accessToken: string, customerId = 'c') => ({
  accessToken,
  expiresInSeconds: 60,
  customerId,
  role: 'CUSTOMER' as const,
});
const signal = () => new AbortController().signal;

function setup() {
  const store = createSessionStore(() => 0);
  const refresh = vi.fn(async () => {
    store.renew(customer('next'));
    return 'refreshed' as const;
  });
  return { store, refresh };
}

afterEach(() => vi.restoreAllMocks());

test('sends a write with the bearer token, its body and the caller headers', async () => {
  const { store, refresh } = setup();
  store.signIn(customer('first'));
  const send = vi.fn<typeof fetch>(async () => new Response('{}'));
  const request = authenticatedApi(store, send, 10000, refresh);

  await request('/api/bookings', {
    signal: signal(),
    method: 'POST',
    body: '{"a":1}',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': 'k1' },
  });

  const init = send.mock.calls[0]![1]!;
  expect(init.method).toBe('POST');
  expect(init.body).toBe('{"a":1}');
  expect(init).toMatchObject({
    credentials: 'same-origin',
    cache: 'no-store',
    redirect: 'error',
  });
  expect(new Headers(init.headers).get('Authorization')).toBe('Bearer first');
  expect(new Headers(init.headers).get('Idempotency-Key')).toBe('k1');
});

test('a caller header can never replace the session token', async () => {
  const { store, refresh } = setup();
  store.signIn(customer('mine'));
  const send = vi.fn<typeof fetch>(async () => new Response('{}'));
  const request = authenticatedApi(store, send, 10000, refresh);

  await request('/api/bookings', {
    signal: signal(),
    headers: { Authorization: 'Bearer forged', authorization: 'Bearer forged' },
  });

  expect(
    new Headers(send.mock.calls[0]![1]!.headers).get('Authorization'),
  ).toBe('Bearer mine');
});

test('nothing is sent without a session or to another origin', async () => {
  const { store, refresh } = setup();
  const send = vi.fn<typeof fetch>();
  const request = authenticatedApi(store, send, 10000, refresh);

  expect((await request('/api/bookings', { signal: signal() })).status).toBe(
    401,
  );
  store.signIn(customer('t'));
  await expect(
    request('https://evil.example/api/x', { signal: signal() }),
  ).rejects.toThrow(TypeError);
  expect(send).not.toHaveBeenCalled();
});

test('exposes the signed-in customer only while the session lasts', () => {
  const { store } = setup();
  expect(store.getCustomerId()).toBeUndefined();
  store.signIn(customer('t', 'cust-1'));
  expect(store.getCustomerId()).toBe('cust-1');
  store.signOut();
  expect(store.getCustomerId()).toBeUndefined();
});
