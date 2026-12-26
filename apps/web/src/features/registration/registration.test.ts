import { expect, test, vi } from 'vitest';
import { countries, countryCodes } from './countries';
import { createRegistrationApi } from './registrationApi';
import type {
  ActivationOutcome,
  RegistrationOutcome,
  ResendOutcome,
} from './registrationApi';
import {
  createActivationFlow,
  createRegistrationFlow,
  createResendFlow,
} from './registrationFlow';
import {
  localToday,
  readRegistration,
  validateRegistration,
} from './registrationRules';
import type { LocalRegistration } from './registrationRules';

const valid: LocalRegistration = {
  email: 'synthetic_user@example.com',
  phone: { dialCode: '+84', number: '900000001' },
  countryOfResidence: 'JP',
  birthday: '1990-01-01',
  passportNumber: null,
  password: 'Synthetic1!',
  repeatPassword: 'Synthetic1!',
};
const today = '2026-12-12';

function response(status: number, body: unknown = {}, headers = {}) {
  return new Response(JSON.stringify(body), { status, headers });
}

function apiWith(result: Response | Error) {
  const send = vi.fn<typeof fetch>(async () => {
    if (result instanceof Error) throw result;
    return result;
  });
  return { send, api: createRegistrationApi(send) };
}

test('CP-REG-S01: reads the form into the contract body without changing the password', () => {
  const form = new FormData();
  form.set('email', ' synthetic_user@example.com ');
  form.set('phone.dialCode', '+84 ');
  form.set('phone.number', '900 000 001');
  form.set('countryOfResidence', 'JP');
  form.set('birthday', '1990-01-01');
  form.set('passportNumber', '  ');
  form.set('password', ' Synthetic1! ');
  form.set('repeatPassword', ' Synthetic1! ');

  expect(readRegistration(form)).toEqual({
    ...valid,
    password: ' Synthetic1! ',
    repeatPassword: ' Synthetic1! ',
  });
  expect(readRegistration(new FormData()).email).toBe('');
});

test('CP-REG-S01: accepts a valid form and reports every missing required field', () => {
  expect(validateRegistration(valid, today)).toEqual({});
  expect(
    Object.keys(validateRegistration(readRegistration(new FormData()), today)),
  ).toEqual([
    'email',
    'phone.dialCode',
    'phone.number',
    'countryOfResidence',
    'birthday',
    'password',
    'repeatPassword',
  ]);
});

test.each([
  ['email', { email: 'a@b@example.com' }],
  ['email', { email: 'a@example' }],
  ['email', { email: 'a.b@example.com' }],
  ['email', { email: 'a'.repeat(250) + '@example.com' }],
  ['phone.dialCode', { phone: { dialCode: '84', number: '1' } }],
  ['phone.number', { phone: { dialCode: '+84', number: '1234567890123' } }],
  ['phone.number', { phone: { dialCode: '+84', number: '12-34' } }],
  ['countryOfResidence', { countryOfResidence: 'ZZ' }],
  ['birthday', { birthday: '2025-02-30' }],
  ['birthday', { birthday: '2026-12-13' }],
  ['passportNumber', { passportNumber: 'P'.repeat(65) }],
  ['repeatPassword', { repeatPassword: 'Synthetic2!' }],
])('CP-REG-M01-M04: rejects an invalid %s: %j', (field, change) => {
  expect(
    Object.keys(validateRegistration({ ...valid, ...change }, today)),
  ).toEqual([field]);
});

test.each(['Short1!', 'nouppercase1!', 'NoNumber!', 'NoSpecial1'])(
  'CP-REG-S04: rejects the weak password %s',
  (password) => {
    expect(
      validateRegistration(
        { ...valid, password, repeatPassword: password },
        today,
      ),
    ).toHaveProperty('password');
  },
);

test('offers every country by name and uses the local calendar day', () => {
  expect(countries).toHaveLength(249);
  expect(new Set(countryCodes).size).toBe(249);
  expect(countries).toContainEqual({ code: 'KR', name: 'South Korea' });
  expect(localToday(new Date(2026, 0, 5, 23, 59))).toBe('2026-01-05');
});

test('sends the contract request and claims an email only when the API confirms it', async () => {
  const { api, send } = apiWith(response(201, { activationEmailSent: true }));
  await expect(api.register(valid)).resolves.toEqual({
    kind: 'created',
    emailSent: true,
  });
  const [path, init] = send.mock.calls[0]!;
  expect(path).toBe('/api/auth/registrations');
  expect(init?.method).toBe('POST');
  expect(JSON.parse(init?.body as string)).toEqual(valid);

  const unconfirmed = apiWith(new Response('not json', { status: 201 }));
  await expect(unconfirmed.api.register(valid)).resolves.toEqual({
    kind: 'created',
    emailSent: false,
  });
});

test('uses the browser fetch by default', async () => {
  const send = vi.fn(async () => response(200));
  vi.stubGlobal('fetch', send);
  await createRegistrationApi().activate('A.synthetic');
  vi.unstubAllGlobals();
  expect(send).toHaveBeenCalledOnce();
});

test('keeps only known field errors from a 400 response', async () => {
  const { api } = apiWith(
    response(400, {
      code: 'VALIDATION_FAILED',
      details: [
        { field: 'email', issue: 'First' },
        { field: 'email', issue: 'Second' },
        { field: 'unknown', issue: 'Ignored' },
        { field: 'birthday', issue: 3 },
        null,
      ],
    }),
  );
  await expect(api.register(valid)).resolves.toEqual({
    kind: 'invalid',
    errors: { email: 'First' },
  });
});

test.each<[Response | Error, RegistrationOutcome]>([
  [response(400, null), { kind: 'invalid', errors: {} }],
  [response(409, { code: 'EMAIL_TAKEN' }), { kind: 'email-taken' }],
  [response(409, { code: 'PHONE_TAKEN' }), { kind: 'phone-taken' }],
  [response(409, {}), { kind: 'unavailable' }],
  [
    response(429, {}, { 'Retry-After': '30' }),
    { kind: 'limited', retryAfter: 30 },
  ],
  [response(429, {}, { 'Retry-After': 'soon' }), { kind: 'limited' }],
  [response(503), { kind: 'unavailable' }],
  [response(502), { kind: 'unknown' }],
  [response(504), { kind: 'unknown' }],
  [new TypeError('offline'), { kind: 'unknown' }],
])('maps registration reply %#', async (reply, outcome) => {
  await expect(apiWith(reply).api.register(valid)).resolves.toEqual(outcome);
});

test.each<[Response | Error, ActivationOutcome]>([
  [response(200), { kind: 'activated' }],
  [response(400), { kind: 'malformed' }],
  [response(410), { kind: 'gone' }],
  [response(429), { kind: 'limited' }],
  [response(503), { kind: 'unavailable' }],
  [response(502), { kind: 'unknown' }],
  [response(504), { kind: 'unknown' }],
  [new TypeError('offline'), { kind: 'unknown' }],
])('maps activation reply %#', async (reply, outcome) => {
  const { api, send } = apiWith(reply);
  await expect(api.activate('A.synthetic')).resolves.toEqual(outcome);
  expect(send.mock.calls[0]![0]).toBe('/api/auth/activations');
  expect(send.mock.calls[0]![1]?.body).toBe('{"token":"A.synthetic"}');
});

test('does not send an invalid form or a duplicate submission', async () => {
  let finish: (outcome: RegistrationOutcome) => void = () => undefined;
  const register = vi.fn(
    () => new Promise<RegistrationOutcome>((resolve) => (finish = resolve)),
  );
  const flow = createRegistrationFlow({ register });
  const changed = vi.fn();
  const stop = flow.subscribe(changed);

  await flow.submit({ ...valid, email: 'invalid' });
  expect(register).not.toHaveBeenCalled();
  expect(flow.getState()).toMatchObject({
    status: 'editing',
    errors: { email: expect.any(String) },
  });

  const first = flow.submit(valid);
  await flow.submit(valid);
  expect(register).toHaveBeenCalledOnce();
  expect(flow.getState()).toEqual({ status: 'submitting' });

  stop();
  finish({ kind: 'created', emailSent: false });
  await first;
  expect(changed).toHaveBeenCalledTimes(2);
  expect(flow.getState()).toEqual({
    status: 'created',
    email: valid.email,
    emailSent: false,
  });
});

test.each<[RegistrationOutcome, object]>([
  [{ kind: 'invalid', errors: { email: 'Bad' } }, { errors: { email: 'Bad' } }],
  [
    { kind: 'invalid', errors: {} },
    { errors: {}, message: expect.stringContaining('not accepted') },
  ],
  [
    { kind: 'email-taken' },
    { errors: { email: expect.stringContaining('already registered') } },
  ],
  [
    { kind: 'phone-taken' },
    { errors: { 'phone.number': expect.stringContaining('already') } },
  ],
  [{ kind: 'limited' }, { message: expect.stringContaining('Wait a minute') }],
  [
    { kind: 'limited', retryAfter: 1 },
    { message: expect.stringContaining('in 1 second.') },
  ],
  [
    { kind: 'unavailable' },
    { message: expect.stringContaining('temporarily unavailable') },
  ],
  [
    { kind: 'unknown' },
    { message: expect.stringContaining('could not confirm') },
  ],
])('returns to an editable form after %j', async (outcome, expected) => {
  const flow = createRegistrationFlow({ register: async () => outcome });
  await flow.submit(valid);
  expect(flow.getState()).toMatchObject({ status: 'editing', ...expected });
});

test('activates once, and only after being asked', async () => {
  const activate = vi.fn(async (): Promise<ActivationOutcome> => ({
    kind: 'activated',
  }));
  const flow = createActivationFlow({ activate }, 'A.synthetic');
  expect(activate).not.toHaveBeenCalled();
  await Promise.all([flow.activate(), flow.activate()]);
  await flow.activate();
  expect(activate).toHaveBeenCalledExactlyOnceWith('A.synthetic');
  expect(flow.getState()).toEqual({ status: 'activated' });

  const missing = createActivationFlow({ activate }, null);
  await missing.activate();
  expect(missing.getState()).toEqual({ status: 'malformed' });
  expect(activate).toHaveBeenCalledOnce();
});

test.each<[ActivationOutcome, string]>([
  [{ kind: 'limited', retryAfter: 5 }, 'in 5 seconds'],
  [{ kind: 'unavailable' }, 'temporarily unavailable'],
  [{ kind: 'unknown' }, 'could not confirm'],
])('keeps the link usable after %j', async (outcome, message) => {
  const flow = createActivationFlow({ activate: async () => outcome }, 'A.x');
  await flow.activate();
  expect(flow.getState()).toEqual({
    status: 'ready',
    message: expect.stringContaining(message),
  });
});

test.each<[Response | Error, ResendOutcome]>([
  [response(202), { kind: 'accepted' }],
  [response(400), { kind: 'invalid' }],
  [
    response(429, {}, { 'Retry-After': '30' }),
    { kind: 'limited', retryAfter: 30 },
  ],
  [response(503), { kind: 'unavailable' }],
  [response(502), { kind: 'unknown' }],
  [response(504), { kind: 'unknown' }],
  [new TypeError('offline'), { kind: 'unknown' }],
])('CP-REG-S03: maps resend reply %#', async (reply, outcome) => {
  const { api, send } = apiWith(reply);
  await expect(api.resendActivation(valid.email)).resolves.toEqual(outcome);
  expect(send.mock.calls[0]![0]).toBe('/api/auth/activations/resend');
  expect(JSON.parse(send.mock.calls[0]![1]?.body as string)).toEqual({
    email: valid.email,
  });
});

test('CP-REG-S03: sends one resend request, and only for a valid email', async () => {
  let finish: (outcome: ResendOutcome) => void = () => undefined;
  const resendActivation = vi.fn(
    () => new Promise<ResendOutcome>((resolve) => (finish = resolve)),
  );
  const flow = createResendFlow({ resendActivation });
  await flow.resend('a.b@example.com');
  expect(resendActivation).not.toHaveBeenCalled();
  expect(flow.getState()).toMatchObject({
    status: 'editing',
    error: expect.stringContaining('name@example.com'),
  });

  const first = flow.resend(` ${valid.email} `);
  await flow.resend(valid.email);
  expect(resendActivation).toHaveBeenCalledExactlyOnceWith(valid.email);
  finish({ kind: 'accepted' });
  await first;
  expect(flow.getState()).toEqual({ status: 'accepted', email: valid.email });
});

test.each<[ResendOutcome, object]>([
  [{ kind: 'invalid' }, { error: expect.stringContaining('not accepted') }],
  [
    { kind: 'limited', retryAfter: 5 },
    { message: expect.stringContaining('in 5 seconds') },
  ],
  [{ kind: 'unavailable' }, { message: expect.stringContaining('right now') }],
  [{ kind: 'unknown' }, { message: expect.stringContaining('confirm') }],
])(
  'lets the customer try the resend again after %j',
  async (outcome, state) => {
    const flow = createResendFlow({ resendActivation: async () => outcome });
    await flow.resend(valid.email);
    expect(flow.getState()).toEqual({ status: 'editing', ...state });
  },
);

test('a refused activation works after the wait, and a lost one is never sent again by itself', async () => {
  const send = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(response(429, {}, { 'Retry-After': '12' }))
    .mockResolvedValueOnce(response(504));
  const flow = createActivationFlow(createRegistrationApi(send), 'A.synthetic');

  await flow.activate();
  expect(flow.getState()).toEqual({
    status: 'ready',
    message: 'Too many attempts. Try again in 12 seconds.',
  });

  await flow.activate();
  expect(flow.getState()).toMatchObject({
    status: 'ready',
    message: expect.stringContaining('could not confirm'),
  });
  expect(send).toHaveBeenCalledTimes(2);

  // The lost request did activate the account, so the link is used up.
  send.mockResolvedValueOnce(response(410));
  await flow.activate();
  expect(flow.getState()).toEqual({ status: 'gone' });
  expect(send).toHaveBeenCalledTimes(3);
});
