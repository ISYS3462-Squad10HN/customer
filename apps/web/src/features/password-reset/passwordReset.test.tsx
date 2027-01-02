// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { createEmailRequestFlow } from '../registration/registrationFlow';
import { ForgotPasswordView } from './ForgotPasswordPage';
import { ResetPasswordPage, ResetPasswordView } from './ResetPasswordPage';
import { createPasswordResetApi } from './passwordResetApi';
import type { ResetOutcome } from './passwordResetApi';
import { createResetFlow } from './passwordResetFlow';

const password = 'Synthetic2!';
const token = 'synthetic-reset-token';

function apiWith(result: Response | Error) {
  const send = vi.fn<typeof fetch>(async () => {
    if (result instanceof Error) throw result;
    return result;
  });
  return { send, api: createPasswordResetApi(send) };
}

const reply = (status: number, body: unknown = {}, headers = {}) =>
  new Response(JSON.stringify(body), { status, headers });

test('asks for a link with the contract body', async () => {
  const { api, send } = apiWith(reply(202));
  await expect(api.request('a@example.com')).resolves.toEqual({
    kind: 'accepted',
  });
  expect(send.mock.calls[0]![0]).toBe('/api/auth/password-resets');
  expect(send.mock.calls[0]![1]?.body).toBe('{"email":"a@example.com"}');
});

test.each<[Response | Error, ResetOutcome]>([
  [reply(200), { kind: 'changed' }],
  [
    reply(400, { details: [{ field: 'password', issue: 'Too short' }] }),
    { kind: 'invalid', errors: { password: 'Too short' } },
  ],
  [
    reply(400, { details: [null, { field: 'token', issue: 'Not valid' }] }),
    { kind: 'malformed' },
  ],
  [new Response('', { status: 400 }), { kind: 'invalid', errors: {} }],
  [reply(410), { kind: 'gone' }],
  [reply(429, {}, { 'Retry-After': '9' }), { kind: 'limited', retryAfter: 9 }],
  [reply(503, { code: 'PASSWORD_NOT_CHANGED' }), { kind: 'unchanged' }],
  // Refused by the gateway before Identity saw them, also when a proxy sends no JSON.
  [reply(413, { code: 'PAYLOAD_TOO_LARGE' }), { kind: 'unchanged' }],
  [new Response('', { status: 413 }), { kind: 'unchanged' }],
  [reply(415, { code: 'UNSUPPORTED_MEDIA_TYPE' }), { kind: 'unchanged' }],
  // The change may have been saved before any of these.
  [reply(503, { code: 'SERVICE_UNAVAILABLE' }), { kind: 'unknown' }],
  [new Response('', { status: 503 }), { kind: 'unknown' }],
  [reply(500, { code: 'PASSWORD_NOT_CHANGED' }), { kind: 'unknown' }],
  [reply(502), { kind: 'unknown' }],
  [reply(504), { kind: 'unknown' }],
  [new TypeError('offline'), { kind: 'unknown' }],
])('maps confirmation reply %#', async (answer, outcome) => {
  const { api, send } = apiWith(answer);
  const input = { token, password, repeatPassword: password };
  await expect(api.confirm(input)).resolves.toEqual(outcome);
  expect(send.mock.calls[0]![0]).toBe('/api/auth/password-resets/confirm');
  expect(JSON.parse(send.mock.calls[0]![1]?.body as string)).toEqual(input);
});

test('sends one valid change and then ends the local session', async () => {
  let finish: (outcome: ResetOutcome) => void = () => undefined;
  const confirm = vi.fn(
    () => new Promise<ResetOutcome>((resolve) => (finish = resolve)),
  );
  const onChanged = vi.fn();
  const flow = createResetFlow({ confirm }, token, onChanged);
  await flow.submit('short', 'other');
  expect(confirm).not.toHaveBeenCalled();
  expect(flow.getState()).toMatchObject({
    errors: {
      password: expect.any(String),
      repeatPassword: expect.any(String),
    },
  });

  const first = flow.submit(password, password);
  await flow.submit(password, password);
  expect(confirm).toHaveBeenCalledExactlyOnceWith({
    token,
    password,
    repeatPassword: password,
  });
  expect(onChanged).not.toHaveBeenCalled();
  finish({ kind: 'changed' });
  await first;
  expect(onChanged).toHaveBeenCalledOnce();
  expect(flow.getState()).toEqual({ status: 'changed' });
});

test.each<[ResetOutcome, object]>([
  [{ kind: 'gone' }, { status: 'gone' }],
  [{ kind: 'malformed' }, { status: 'malformed' }],
  [
    { kind: 'invalid', errors: { password: 'Server rule' } },
    { status: 'editing', errors: { password: 'Server rule' } },
  ],
  [
    { kind: 'invalid', errors: {} },
    { message: expect.stringContaining('not accepted') },
  ],
  [
    { kind: 'limited', retryAfter: 5 },
    { message: expect.stringContaining('in 5 seconds') },
  ],
  [{ kind: 'unknown' }, { message: expect.stringContaining('could not') }],
  [
    { kind: 'unchanged' },
    { message: expect.stringContaining('was not changed') },
  ],
])('explains %j and keeps the local session', async (outcome, state) => {
  const onChanged = vi.fn();
  const flow = createResetFlow(
    { confirm: async () => outcome },
    token,
    onChanged,
  );
  await flow.submit(password, password);
  expect(flow.getState()).toMatchObject(state);
  expect(onChanged).not.toHaveBeenCalled();
});

test('a refused change works after the wait, and a lost one is never sent again by itself', async () => {
  const send = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(reply(429, {}, { 'Retry-After': '12' }))
    .mockResolvedValueOnce(reply(504));
  const onChanged = vi.fn();
  const flow = createResetFlow(createPasswordResetApi(send), token, onChanged);

  await flow.submit(password, password);
  expect(flow.getState()).toMatchObject({
    status: 'editing',
    message: 'Too many attempts. Try again in 12 seconds.',
  });
  await flow.submit(password, password);
  expect(flow.getState()).toMatchObject({
    status: 'editing',
    message: expect.stringContaining('could not confirm the change'),
  });
  expect(send).toHaveBeenCalledTimes(2);
  expect(onChanged).not.toHaveBeenCalled();
});

test.each([413, 415])(
  'a change the gateway refused with %i never suggests that the new password works',
  async (status) => {
    const onChanged = vi.fn();
    const flow = createResetFlow(apiWith(reply(status)).api, token, onChanged);
    await flow.submit(password, password);
    expect(flow.getState()).toEqual({
      status: 'editing',
      errors: {},
      message:
        'Your password was not changed. Try again shortly. If your link no longer works, request a new one.',
    });
    expect(onChanged).not.toHaveBeenCalled();
  },
);

test('an ambiguous 503 never promises that the link or password is unchanged', async () => {
  const { api } = apiWith(reply(503, { code: 'SERVICE_UNAVAILABLE' }));
  const onChanged = vi.fn();
  const flow = createResetFlow(api, token, onChanged);
  await flow.submit(password, password);
  expect(flow.getState()).toEqual({
    status: 'editing',
    errors: {},
    message:
      'We could not confirm the change. Try signing in with your new password before you try again here.',
  });
  expect(onChanged).not.toHaveBeenCalled();
});

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

async function submit(values: Record<string, string>) {
  await act(async () => {
    for (const [name, value] of Object.entries(values)) {
      const input = host.querySelector<HTMLInputElement>(`[name=${name}]`)!;
      Object.getOwnPropertyDescriptor(
        HTMLInputElement.prototype,
        'value',
      )!.set!.call(input, value);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    }
  });
  await act(async () =>
    host
      .querySelector('form')!
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })),
  );
}

test('confirms a request without revealing an account', async () => {
  const request = vi.fn(async () => ({ kind: 'accepted' as const }));
  await act(async () =>
    root.render(<ForgotPasswordView flow={createEmailRequestFlow(request)} />),
  );
  await submit({ email: 'synthetic_user@example.com' });
  expect(request).toHaveBeenCalledWith('synthetic_user@example.com');
  expect(host.querySelector('[role=status]')?.textContent).toMatch(
    /^If synthetic_user@example.com has an active account/,
  );
  expect(host.querySelector('a[href="/sign-in"]')).not.toBeNull();
});

test('moves focus to the first error, then to the result', async () => {
  const flow = createResetFlow(
    { confirm: async () => ({ kind: 'changed' }) },
    token,
    () => undefined,
  );
  await act(async () => root.render(<ResetPasswordView flow={flow} />));
  await submit({ password, repeatPassword: 'Different2!' });
  expect(document.activeElement?.getAttribute('name')).toBe('repeatPassword');

  await submit({ password, repeatPassword: password });
  expect(document.activeElement?.textContent).toBe('Password changed');
  expect(host.querySelector('a[href="/sign-in"]')).not.toBeNull();
});

test('announces a pending change from outside the busy form', async () => {
  let finish: (outcome: ResetOutcome) => void = () => undefined;
  const flow = createResetFlow(
    {
      confirm: () => new Promise<ResetOutcome>((resolve) => (finish = resolve)),
    },
    token,
    () => undefined,
  );
  await act(async () => root.render(<ResetPasswordView flow={flow} />));
  await submit({ password, repeatPassword: password });
  const status = host.querySelector('p.registration__live[role="status"]');
  expect(status?.textContent).toBe('Saving your new password.');
  expect(status?.closest('[aria-busy]')).toBeNull();
  await act(async () => finish({ kind: 'changed' }));
});

test.each([
  ['an expired link', { kind: 'gone' as const }, 'Link no longer works'],
  ['a refused link', { kind: 'malformed' as const }, 'Link not recognised'],
])('offers a new link after %s', async (_, outcome, title) => {
  const flow = createResetFlow(
    { confirm: async () => outcome },
    token,
    () => undefined,
  );
  await act(async () => root.render(<ResetPasswordView flow={flow} />));
  await submit({ password, repeatPassword: password });
  expect(document.activeElement?.textContent).toBe(title);
  expect(host.querySelector('a[href="/forgot-password"]')).not.toBeNull();
});

test('shows the form only for a link that carries a token', async () => {
  await act(async () =>
    root.render(<ResetPasswordPage href="/reset-password" />),
  );
  expect(host.querySelector('h1')?.textContent).toBe('Link not recognised');
  await act(async () =>
    root.render(<ResetPasswordPage href={'/reset-password#token=' + token} />),
  );
  expect(host.querySelector('h1')?.textContent).toBe('Set a new password');
  expect(host.innerHTML).not.toContain(token);
});
