import { expect, test, vi } from 'vitest';
import { authenticatedApi } from '../../shared/http';
import { createProfileApi } from './profileApi';

const saved = {
  customerId: '0193c1f0-0000-7000-8000-000000000001',
  email: 'synthetic@example.test',
  phone: { dialCode: '+84', number: '912345678' },
  countryOfResidence: 'VN',
  birthday: '1999-04-02',
  passportNumber: null,
  authMethod: 'LOCAL',
  avatarUrl: null,
};
const profile = {
  email: saved.email,
  phone: saved.phone,
  countryOfResidence: 'VN',
  birthday: '1999-04-02',
  passportNumber: null,
  authMethod: 'LOCAL',
  avatarUrl: null,
};
const signal = new AbortController().signal;
const owner = { customerId: saved.customerId, isCurrent: () => true };
const someoneElse = {
  ...saved,
  customerId: '0193c1f0-0000-7000-8000-000000000002',
  email: 'other@example.test',
};

function answers(...responses: (Response | Error)[]) {
  const request = vi.fn(async () => {
    const next = responses.shift();
    if (!next || next instanceof Error) throw next ?? new Error('No answer');
    return next;
  });
  return { request, api: createProfileApi(request, owner) };
}

test('CP-PROFILE-S01: reads the customer’s own profile', async () => {
  const { request, api } = answers(Response.json(saved));
  expect(await api.read(signal)).toEqual({ kind: 'profile', profile });
  expect(request).toHaveBeenCalledWith('/api/customers/me', { signal });
});

test('accepts a profile without the optional passport number', async () => {
  const { passportNumber: _, ...without } = saved;
  const { api } = answers(Response.json(without));
  expect(await api.read(signal)).toEqual({ kind: 'profile', profile });
});

test.each([
  ['Identity has not enabled it', new Response(null, { status: 404 })],
])('the page is disabled while %s', async (_, response) => {
  expect(await answers(response).api.read(signal)).toEqual({
    kind: 'disabled',
  });
});

test.each([
  ['an outage', new Response(null, { status: 503 })],
  ['no answer', new Error('offline')],
  ['a page instead of JSON', new Response('<html>', { status: 200 })],
  ['a missing phone', Response.json({ ...saved, phone: undefined })],
  ['a phone without a number', Response.json({ ...saved, phone: {} })],
  ['a missing birthday', Response.json({ ...saved, birthday: null })],
  ['a wrong passport', Response.json({ ...saved, passportNumber: 7 })],
  ['an unknown method', Response.json({ ...saved, authMethod: 'FACEBOOK' })],
])('reading reports %s as unavailable', async (_, response) => {
  expect(await answers(response).api.read(signal)).toEqual({
    kind: 'unavailable',
  });
});

test('CP-PROFILE-U01: sends a merge patch and returns the saved account', async () => {
  const { request, api } = answers(
    Response.json({ ...saved, passportNumber: 'B1234567' }),
  );
  expect(await api.save({ passportNumber: 'B1234567' })).toEqual({
    kind: 'profile',
    profile: { ...profile, passportNumber: 'B1234567' },
  });
  expect(request).toHaveBeenCalledExactlyOnceWith('/api/customers/me', {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/merge-patch+json' },
    body: '{"passportNumber":"B1234567"}',
  });
});

test('names the fields Identity refused', async () => {
  const { api } = answers(
    Response.json(
      {
        code: 'VALIDATION_FAILED',
        details: [
          { field: 'countryOfResidence', issue: 'Cannot move yet' },
          { field: 'phone.number', issue: 'Too short' },
          { field: 'unknown', issue: 'Ignored' },
        ],
      },
      { status: 400 },
    ),
  );
  expect(await api.save({ countryOfResidence: 'DE' })).toEqual({
    kind: 'invalid',
    errors: {
      countryOfResidence: 'Cannot move yet',
      'phone.number': 'Too short',
    },
  });
});

test.each([
  [
    { kind: 'phone-taken' },
    Response.json({ code: 'PHONE_TAKEN' }, { status: 409 }),
  ],
  [
    { kind: 'limited', retryAfter: 7 },
    new Response(null, { status: 429, headers: { 'Retry-After': '7' } }),
  ],
  // The edit may have been saved, so none of these says it was not.
  [{ kind: 'unknown' }, Response.json({ code: 'OTHER' }, { status: 409 })],
  [{ kind: 'unknown' }, new Response(null, { status: 503 })],
  [{ kind: 'unknown' }, new Response(null, { status: 504 })],
  [{ kind: 'unknown' }, new Response('<html>', { status: 200 })],
  [{ kind: 'unknown' }, new Error('offline')],
])('a save ends as %o', async (outcome, response) => {
  const { request, api } = answers(response);
  expect(await api.save({ birthday: '2000-01-01' })).toEqual(outcome);
  expect(request).toHaveBeenCalledOnce();
});

/** The real authenticated client, with an access token that Identity no longer accepts. */
function expired(refreshed: 'refreshed' | 'unavailable') {
  let token = 'old';
  const sent: string[] = [];
  const send = vi.fn(async (_url: RequestInfo | URL, init?: RequestInit) => {
    const bearer = new Headers(init?.headers).get('Authorization');
    sent.push(`${init?.method ?? 'GET'} ${bearer}`);
    return bearer === 'Bearer new'
      ? Response.json(saved)
      : new Response(null, { status: 401 });
  });
  const request = authenticatedApi(
    { getAccessToken: () => token, getSessionKey: () => 'key' },
    send,
    1000,
    async () => {
      if (refreshed === 'refreshed') token = 'new';
      return refreshed;
    },
  );
  return { api: createProfileApi(request, owner), sent };
}

test('a save after the access token expired is sent again with a new token', async () => {
  const { api, sent } = expired('refreshed');
  expect(await api.save({ birthday: '1999-04-02' })).toEqual({
    kind: 'profile',
    profile,
  });
  expect(sent).toEqual([
    'PATCH Bearer old',
    'GET Bearer old',
    'GET Bearer new',
    'PATCH Bearer new',
  ]);
});

test('a save is not repeated when no new token arrives', async () => {
  const { api, sent } = expired('unavailable');
  expect(await api.save({ birthday: '1999-04-02' })).toEqual({
    kind: 'unknown',
  });
  expect(sent).toEqual(['PATCH Bearer old', 'GET Bearer old']);
});

const picture = new File(['synthetic'], 'me.jpg', { type: 'image/jpeg' });

test('CP-PROFILE-M01: sends the picture itself and returns its link', async () => {
  const avatarUrl = 'https://portal.example/api/customers/avatars/link';
  const { request, api } = answers(
    Response.json({ avatarUrl, width: 256, height: 256 }),
  );
  expect(await api.upload(picture)).toEqual({ kind: 'uploaded', avatarUrl });
  expect(request).toHaveBeenCalledWith('/api/customers/me/avatar', {
    method: 'PUT',
    headers: { 'Content-Type': 'image/jpeg' },
    body: picture,
  });
});

test('an expired token is replaced once, and then the picture is sent again', async () => {
  const avatarUrl = 'https://portal.example/api/customers/avatars/link';
  const { request, api } = answers(
    new Response(null, { status: 401 }),
    Response.json(saved),
    Response.json({ avatarUrl }),
  );
  expect(await api.upload(picture)).toEqual({ kind: 'uploaded', avatarUrl });
  expect(request).toHaveBeenCalledTimes(3);
});

test.each([
  [{ kind: 'unreadable' }, new Response(null, { status: 400 })],
  [{ kind: 'too-large' }, new Response('<html>', { status: 413 })],
  [
    { kind: 'limited', retryAfter: 7 },
    new Response(null, { status: 429, headers: { 'Retry-After': '7' } }),
  ],
  [{ kind: 'unknown' }, new Response(null, { status: 503 })],
  [{ kind: 'unknown' }, new Response('<html>', { status: 200 })],
  [{ kind: 'unknown' }, new Error('offline')],
])('an upload can end with %j', async (outcome, response) => {
  expect(await answers(response).api.upload(picture)).toEqual(outcome);
});

test.each([
  ['504', new Response(null, { status: 504 })],
  ['no answer', new Error('offline')],
])(
  'CP-PROFILE-M01: after %s the profile says which picture is saved',
  async (_name, response) => {
    const avatarUrl = 'https://portal.example/api/customers/avatars/fresh';
    const { request, api } = answers(
      response,
      Response.json({ ...saved, avatarUrl }),
    );
    expect(await api.upload(picture)).toEqual({ kind: 'unknown', avatarUrl });
    expect(request).toHaveBeenLastCalledWith('/api/customers/me', {});
    // Another customer's picture is never taken for this one's.
    const other = answers(
      new Response(null, { status: 504 }),
      Response.json({ ...someoneElse, avatarUrl }),
    );
    expect(await other.api.upload(picture)).toEqual({ kind: 'unknown' });
  },
);

test.each([
  ['the renewed session reads another customer', someoneElse, true],
  ['another session has replaced this one', saved, false],
])(
  'CP-PROFILE-M01: a refused picture is not sent again when %s',
  async (_name, body, current) => {
    const responses = [
      new Response(null, { status: 401 }),
      Response.json(body),
      Response.json({ avatarUrl: 'https://portal.example/wrong-account' }),
    ];
    const request = vi.fn(async () => responses.shift()!);
    const api = createProfileApi(request, {
      ...owner,
      isCurrent: () => current,
    });
    expect(await api.upload(picture)).toEqual({ kind: 'unknown' });
    expect(request).toHaveBeenCalledTimes(2);
  },
);

test.each([
  ['another customer', someoneElse],
  ['nobody', { ...saved, customerId: undefined }],
])(
  'CP-PROFILE-S01: a profile that names %s is never shown',
  async (_name, body) => {
    const { api } = answers(Response.json(body), Response.json(body));
    expect(await api.read(signal)).toEqual({ kind: 'unavailable' });
    expect(await api.save({ birthday: '1999-04-02' })).toEqual({
      kind: 'unknown',
    });
  },
);

test('CP-PROFILE-U01: a refused save is not sent again when the renewed session reads another customer', async () => {
  const { request, api } = answers(
    new Response(null, { status: 401 }),
    Response.json(someoneElse),
    Response.json(saved),
  );
  expect(await api.save({ birthday: '1999-04-02' })).toEqual({
    kind: 'unknown',
  });
  expect(request).toHaveBeenCalledTimes(2);
});

test('CP-PROFILE-U01: a refused save is not sent again after another session has replaced this one', async () => {
  let current = true;
  const read = Response.json(saved);
  // The other tab's account arrives while the answer is being read.
  vi.spyOn(read, 'json').mockImplementation(async () => {
    current = false;
    return saved;
  });
  const responses = [new Response(null, { status: 401 }), read];
  const request = vi.fn(async () => responses.shift() ?? Response.json(saved));
  const api = createProfileApi(request, {
    ...owner,
    isCurrent: () => current,
  });
  expect(await api.save({ birthday: '1999-04-02' })).toEqual({
    kind: 'unknown',
  });
  expect(request).toHaveBeenCalledTimes(2);
});
