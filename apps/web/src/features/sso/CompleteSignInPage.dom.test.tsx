// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { createSessionStore } from '../sign-in/session';
import { readProfile } from '../registration/registrationRules';
import { CompleteSignIn, providerReply } from './CompleteSignInPage';
import { GoogleSignIn, returnToOf, ssoReturnKey } from './GoogleSignIn';
import { createSsoApi } from './ssoApi';
import type { SsoApi, SsoCompletion, SsoRegistrationOutcome } from './ssoApi';

(
  globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }
).IS_REACT_ACT_ENVIRONMENT = true;

const signedIn = {
  kind: 'signed-in',
  session: {
    accessToken: 'jwe',
    expiresInSeconds: 900,
    customerId: 'c-1',
    role: 'CUSTOMER',
  },
} as const;

const registration: SsoCompletion = {
  kind: 'registration',
  registrationToken: 'sealed',
  missingFields: [],
};

let host: HTMLDivElement | undefined;
beforeEach(() => {
  window.sessionStorage.clear();
  window.history.replaceState(null, '', '/');
});
afterEach(() => host?.remove());

/** An answer that arrives when the test gives it. */
function later<T>() {
  let give!: (value: T) => void;
  const answer = new Promise<T>((resolve) => {
    give = resolve;
  });
  return { answer, give };
}

async function mount(
  completion: SsoCompletion | Promise<SsoCompletion>,
  registrations: (
    SsoRegistrationOutcome | Promise<SsoRegistrationOutcome>
  )[] = [],
  href = '/sign-in/complete?code=c&state=s',
  store = createSessionStore(),
  strict = false,
  client?: SsoApi,
) {
  window.history.replaceState(null, '', href);
  const complete = vi.fn<SsoApi['complete']>(
    client?.complete ?? (async () => completion),
  );
  const register = vi.fn<SsoApi['register']>(
    client?.register ?? (async () => registrations.shift() ?? signedIn),
  );
  const api = { complete, register };
  const session = { ...store, signIn: vi.fn(store.signIn) };
  const navigate = vi.fn();
  host?.remove();
  host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);
  const page = (
    <CompleteSignIn
      href={href}
      api={api}
      session={session}
      navigate={navigate}
    />
  );
  await act(async () => {
    root.render(strict ? <StrictMode>{page}</StrictMode> : page);
  });
  const form = () => host!.querySelector('form')!;
  const field = (name: string) =>
    form().elements.namedItem(name) as HTMLInputElement | HTMLSelectElement;
  const submit = () =>
    act(async () => {
      form().requestSubmit();
    });
  const leave = () => act(async () => root.unmount());
  return { api, session, navigate, form, field, submit, leave, host };
}

function fill(field: (name: string) => HTMLInputElement | HTMLSelectElement) {
  field('phone.dialCode').value = '+84';
  field('phone.number').value = '912 345 678';
  field('countryOfResidence').value = 'VN';
  field('birthday').value = '1999-04-02';
}

test('reads the reply Google added to the page', () => {
  expect(providerReply('/sign-in/complete?code=a&state=b')).toEqual({
    code: 'a',
    state: 'b',
    error: null,
  });
  expect(providerReply('/sign-in/complete?error=access_denied').error).toBe(
    'access_denied',
  );
});

test('a returning customer is signed in and sent back, and the code leaves the address bar', async () => {
  window.sessionStorage.setItem(ssoReturnKey, '/trips');
  const page = await mount(signedIn);

  expect(page.api.complete).toHaveBeenCalledWith(
    'c',
    's',
    expect.any(AbortSignal),
  );
  expect(page.session.signIn).toHaveBeenCalledWith(signedIn.session);
  expect(page.navigate).toHaveBeenCalledWith('/trips', true);
  expect(window.location.search).toBe('');
  expect(window.sessionStorage.getItem(ssoReturnKey)).toBeNull();
});

test('without a return path the customer lands on Account', async () => {
  const page = await mount(signedIn);
  expect(page.navigate).toHaveBeenCalledWith('/account', true);
});

// Only access_denied is the customer's choice. The others are RFC 6749 and OpenID Connect faults, an
// error this page does not know, and an error that comes with a code.
test.each([
  ['?error=access_denied&state=s', 'was cancelled', 'status'],
  ['?error=server_error&state=s', 'did not finish', 'alert'],
  ['?error=temporarily_unavailable&state=s', 'did not finish', 'alert'],
  ['?error=invalid_request', 'did not finish', 'alert'],
  ['?error=interaction_required&state=s', 'did not finish', 'alert'],
  ['?error=something_new&state=s', 'did not finish', 'alert'],
  ['?error=&state=s', 'did not finish', 'alert'],
  ['?error=server_error&code=c&state=s', 'did not finish', 'alert'],
  ['?error=access_denied&code=c&state=s', 'was cancelled', 'status'],
  ['', 'has expired', 'alert'],
  ['?code=c', 'has expired', 'alert'],
])('%s is not sent to Identity', async (query, title, role) => {
  const page = await mount(signedIn, [], '/sign-in/complete' + query);
  expect(page.api.complete).not.toHaveBeenCalled();
  expect(page.api.register).not.toHaveBeenCalled();
  expect(page.session.signIn).not.toHaveBeenCalled();
  expect(page.host.querySelector('h1')!.textContent).toContain(title);
  expect(page.host.querySelector(`[role="${role}"]`)).not.toBeNull();
  expect(document.activeElement).toBe(page.host.querySelector('h1'));
  expect(page.host.textContent).toContain('Try Google again');
  expect(page.host.textContent).toContain('Sign in with your password');
  expect(window.location.search).toBe('');
});

test('both ways to try again still lead back to the page the customer came from', async () => {
  window.sessionStorage.setItem(ssoReturnKey, '/trips');
  const page = await mount(
    signedIn,
    [],
    '/sign-in/complete?error=server_error&state=s',
  );
  const links = [...page.host.querySelectorAll('a')].map((link) =>
    link.getAttribute('href'),
  );
  expect(links).toEqual([
    '/api/auth/sso/google/authorization?returnTo=%2Ftrips',
    '/sign-in?returnTo=%2Ftrips',
  ]);
});

test.each([
  ['expired', 'has expired'],
  ['denied', 'could not confirm'],
  ['unavailable', 'temporarily unavailable'],
] as const)('a %s callback explains what to do next', async (kind, title) => {
  window.sessionStorage.setItem(ssoReturnKey, '/trips');
  const page = await mount({ kind });
  // Starts over with Google and never sends the used code again.
  expect(page.host.querySelector('.sso__google')!.getAttribute('href')).toBe(
    '/api/auth/sso/google/authorization?returnTo=%2Ftrips',
  );
  expect(page.host.querySelector('button')).toBeNull();
  expect(page.api.complete).toHaveBeenCalledTimes(1);
  expect(page.host.querySelector('h1')!.textContent).toContain(title);
  expect(page.host.querySelector('[role="alert"]')).not.toBeNull();
  expect(page.session.signIn).not.toHaveBeenCalled();
});

test('an email that already has an account leads to every way to sign in', async () => {
  window.sessionStorage.setItem(ssoReturnKey, '/trips');
  const page = await mount({ kind: 'email-taken' });
  const heading = page.host.querySelector('h1')!;
  expect(heading.textContent).toBe('This email already has an account');
  expect(document.activeElement).toBe(heading);
  expect(page.host.querySelector('[role="alert"]')!.textContent).toContain(
    'using your existing method',
  );
  // That account may have no password, and the same Google account would be refused again.
  expect(page.host.textContent).not.toContain('password');
  expect(page.host.querySelector('.sso__google')).toBeNull();
  expect(page.host.querySelector('form')).toBeNull();
  const links = [...page.host.querySelectorAll('a')];
  expect(links.map((link) => link.getAttribute('href'))).toEqual([
    '/sign-in?returnTo=%2Ftrips',
  ]);
  expect(page.session.signIn).not.toHaveBeenCalled();
});

test('a new customer adds the missing fields and sets no password', async () => {
  const page = await mount({
    kind: 'registration',
    registrationToken: 'sealed',
    missingFields: ['phone', 'countryOfResidence', 'birthday'],
  });

  expect(page.host.querySelector('h1')!.textContent).toContain('Finish');
  // The form replaced the "Signing you in" page, so focus starts at its heading.
  expect(document.activeElement).toBe(page.host.querySelector('h1'));
  expect(page.host.querySelector('input[type="password"]')).toBeNull();
  for (const name of [
    'phone.number',
    'countryOfResidence',
    'birthday',
    'passportNumber',
  ]) {
    expect(page.field(name)).not.toBeNull();
  }

  await page.submit();
  expect(page.api.register).not.toHaveBeenCalled();
  expect(document.activeElement).toBe(page.field('phone.dialCode'));

  fill(page.field);
  await page.submit();
  expect(page.api.register).toHaveBeenCalledWith(
    'sealed',
    {
      phone: { dialCode: '+84', number: '912345678' },
      countryOfResidence: 'VN',
      birthday: '1999-04-02',
      passportNumber: null,
    },
    expect.any(AbortSignal),
  );
  expect(page.session.signIn).toHaveBeenCalledWith(signedIn.session);
  expect(page.navigate).toHaveBeenCalledWith('/account', true);
});

test('a form that was already sent offers the way in instead of a dead end', async () => {
  const page = await mount(registration, [{ kind: 'account-exists' }]);
  fill(page.field);
  await page.submit();
  const heading = page.host.querySelector('h1')!;
  expect(heading.textContent).toContain('already have an account');
  expect(document.activeElement).toBe(heading);
  expect(page.host.querySelector('.sso__google')!.textContent).toBe(
    'Continue with Google',
  );
  expect(page.host.querySelector('form')).toBeNull();
  expect(page.session.signIn).not.toHaveBeenCalled();
});

test('a code refused by the rate limit is still good, and the customer sends it again', async () => {
  const page = await mount({ kind: 'limited', retryAfter: 41 });
  expect(page.host.querySelector('[role="alert"]')!.textContent).toContain(
    'Try again in 41 seconds',
  );
  expect(document.activeElement).toBe(page.host.querySelector('h1'));
  // Starting over with Google is not needed, so it is not offered.
  expect(page.host.textContent).not.toContain('Try Google again');
  expect(page.api.complete).toHaveBeenCalledTimes(1);

  page.api.complete.mockResolvedValueOnce(signedIn);
  await act(async () => page.host.querySelector('button')!.click());
  expect(page.api.complete.mock.calls.map(([code, state]) => [code, state]))
    // The same code twice: Identity never saw the first one.
    .toEqual([
      ['c', 's'],
      ['c', 's'],
    ]);
  expect(page.session.signIn).toHaveBeenCalledExactlyOnceWith(signedIn.session);
});

test('a code whose answer was lost is never sent again', async () => {
  const page = await mount({ kind: 'unknown' });
  expect(page.host.querySelector('h1')!.textContent).toBe(
    'We could not confirm your sign-in',
  );
  expect(page.host.textContent).toContain('may or may not have finished');
  expect(page.host.textContent).toContain('Try Google again');
  expect(page.host.querySelector('button')).toBeNull();
  expect(page.api.complete).toHaveBeenCalledTimes(1);
  expect(page.session.signIn).not.toHaveBeenCalled();
});

test('a registration refused by the rate limit keeps the form for the customer to send again', async () => {
  const page = await mount(registration, [{ kind: 'limited', retryAfter: 1 }]);
  fill(page.field);
  await page.submit();
  expect(page.host.textContent).toContain('Try again in 1 second.');
  expect(page.field('phone.number').value).toBe('912 345 678');
  expect(page.api.register).toHaveBeenCalledTimes(1);
  await page.submit();
  expect(page.api.register).toHaveBeenCalledTimes(2);
  expect(page.session.signIn).toHaveBeenCalledExactlyOnceWith(signedIn.session);
});

// Identity creates the account before it opens the session, so the same 503 can come before or after.
test.each([
  ['503 after the account was created', 503, true],
  ['503 before anything was created', 503, false],
  ['504 after the account was created', 504, true],
  ['502 before anything was created', 502, false],
  ['lost answer after the account was created', undefined, true],
])(
  'a %s asks Google first and never sends the form again',
  async (_, status, created) => {
    const returnTo = '/trips?source=inbox#latest';
    window.sessionStorage.setItem(ssoReturnKey, returnTo);
    let accountExists = false;
    const sent: string[] = [];
    const client = createSsoApi(async (input, init) => {
      const path = (input as string).split('?')[0]!;
      sent.push(`${init!.method} ${path}`);
      if (path === '/api/auth/sso/registrations') {
        accountExists = created;
        if (!status) throw new TypeError('connection lost');
        return Response.json({}, { status });
      }
      return Response.json(
        accountExists
          ? {
              status: 'AUTHENTICATED',
              accessToken: 'jwe',
              expiresInSeconds: 900,
              customer: { customerId: 'c-1', role: 'CUSTOMER' },
            }
          : { status: 'REGISTRATION_REQUIRED', registrationToken: 'sealed' },
      );
    });
    const open = (query: string) =>
      mount(
        registration,
        [],
        '/sign-in/complete' + query,
        undefined,
        false,
        client,
      );
    const callback = 'GET /api/auth/sso/google/callback';
    const post = 'POST /api/auth/sso/registrations';

    const page = await open('?code=c&state=s');
    fill(page.field);
    await page.submit();
    const heading = page.host.querySelector('h1')!;
    expect(heading.textContent).toBe('Your account may already exist');
    expect(document.activeElement).toBe(heading);
    expect(page.host.textContent).not.toContain('could not create');
    expect(page.host.querySelector('form')).toBeNull();
    expect(page.host.querySelector('button')).toBeNull();
    const google = page.host.querySelector<HTMLAnchorElement>('.sso__google')!;
    expect(google.textContent).toBe('Continue with Google');
    expect(google.getAttribute('href')).toBe(
      `/api/auth/sso/google/authorization?${new URLSearchParams({ returnTo })}`,
    );
    expect(sent).toEqual([callback, post]);
    google.addEventListener('click', (event) => event.preventDefault());
    google.click();
    await page.leave();

    const next = await open('?code=c2&state=s2');
    expect(sent).toEqual([callback, post, callback]);
    if (created) {
      expect(next.session.signIn).toHaveBeenCalledTimes(1);
      expect(next.navigate).toHaveBeenCalledWith(returnTo, true);
    } else {
      // Only now is the customer asked for the details again.
      expect(next.form()).not.toBeNull();
      expect(next.session.signIn).not.toHaveBeenCalled();
      expect(window.sessionStorage.getItem(ssoReturnKey)).toBe(returnTo);
    }
  },
);

test('registration answers keep the form and never join accounts', async () => {
  const page = await mount(registration, [
    { kind: 'email-taken' },
    { kind: 'phone-taken' },
    { kind: 'invalid', errors: { birthday: 'Too old' } },
    { kind: 'unavailable' },
    { kind: 'expired' },
  ]);
  fill(page.field);

  await page.submit();
  expect(page.host.textContent).toContain('never joined automatically');
  expect(page.host.textContent).toContain('using your existing method');
  expect(page.host.textContent).not.toContain('sign in with your password');
  await page.submit();
  expect(page.host.textContent).toContain(
    'This phone number already has an account',
  );
  expect(document.activeElement).toBe(page.field('phone.number'));
  await page.submit();
  expect(document.activeElement).toBe(page.field('birthday'));
  await page.submit();
  expect(page.host.textContent).toContain('could not create your account');
  expect(page.field('phone.number').value).toBe('912 345 678');
  await page.submit();
  expect(page.host.querySelector('h1')!.textContent).toContain('has expired');
  expect(page.session.signIn).not.toHaveBeenCalled();
});

test('React development mode, which runs effects twice, redeems a code once', async () => {
  const page = await mount(signedIn, [], undefined, undefined, true);
  expect(page.api.complete).toHaveBeenCalledTimes(1);
  expect(page.session.signIn).toHaveBeenCalledTimes(1);
  expect(page.navigate).toHaveBeenCalledTimes(1);
});

const other = { ...signedIn.session, accessToken: 'jwe-2', customerId: 'c-2' };

test.each([
  ['a sign-out', undefined],
  ['another sign-in', 'c-2'],
])(
  'the same reply opened again after %s asks Identity and leaves the session alone',
  async (_, customerId) => {
    const store = createSessionStore();
    const first = await mount(signedIn, [], undefined, store);
    expect(store.getCustomerId()).toBe('c-1');
    await first.leave();
    store.signOut();
    if (customerId) store.signIn(other);

    // Identity refuses a state it has seen before (#325).
    const again = await mount({ kind: 'expired' }, [], undefined, store);
    expect(again.api.complete).toHaveBeenCalledTimes(1);
    expect(again.host.querySelector('h1')!.textContent).toContain(
      'has expired',
    );
    expect(again.session.signIn).not.toHaveBeenCalled();
    expect(store.getCustomerId()).toBe(customerId);
  },
);

test('the same code with another state is a new request, and the first answer no longer counts', async () => {
  const store = createSessionStore();
  const slow = later<SsoCompletion>();
  const first = await mount(
    slow.answer,
    [],
    '/sign-in/complete?code=c&state=first',
    store,
  );
  await first.leave();
  const second = await mount(
    { kind: 'denied' },
    [],
    '/sign-in/complete?code=c&state=second',
    store,
  );
  expect(second.api.complete).toHaveBeenCalledWith(
    'c',
    'second',
    expect.any(AbortSignal),
  );
  await act(async () => slow.give(signedIn));
  expect(store.getSession().status).toBe('signed-out');
  expect(second.host.querySelector('h1')!.textContent).toContain(
    'could not confirm',
  );
});

test('leaving during a delayed callback cancels it and never signs in', async () => {
  const slow = later<SsoCompletion>();
  const page = await mount(slow.answer);
  await page.leave();
  expect(page.api.complete.mock.calls[0]![2]!.aborted).toBe(true);
  await act(async () => slow.give(signedIn));
  expect(page.session.signIn).not.toHaveBeenCalled();
  expect(page.navigate).not.toHaveBeenCalled();
});

test('leaving the registration form during a delayed answer cancels it and never signs in', async () => {
  const slow = later<SsoRegistrationOutcome>();
  const page = await mount(registration, [slow.answer]);
  fill(page.field);
  await page.submit();
  expect(page.host.textContent).toContain('Creating account…');
  // The message follows the busy form, so it is read while the request runs.
  const status = page.host.querySelector('p.registration__live[role="status"]');
  expect(status?.textContent).toBe('Creating your account.');
  expect(status?.closest('[aria-busy]')).toBeNull();
  await page.leave();
  expect(page.api.register.mock.calls[0]![2]!.aborted).toBe(true);
  await act(async () => slow.give(signedIn));
  expect(page.session.signIn).not.toHaveBeenCalled();
  expect(page.navigate).not.toHaveBeenCalled();
});

test('a sign-out in another tab makes a delayed callback or registration start again', async () => {
  const store = createSessionStore();
  const callback = later<SsoCompletion>();
  const first = await mount(callback.answer, [], undefined, store);
  store.signOut();
  await act(async () => callback.give(signedIn));
  expect(first.host.querySelector('h1')!.textContent).toContain('has expired');
  await first.leave();

  const answer = later<SsoRegistrationOutcome>();
  const second = await mount(registration, [answer.answer], undefined, store);
  fill(second.field);
  await second.submit();
  store.signOut();
  await act(async () => answer.give(signedIn));
  expect(second.host.querySelector('h1')!.textContent).toContain('has expired');
  expect(store.getSession().status).toBe('signed-out');
});

test('a customer whose earlier session came back moves on instead of starting again', async () => {
  window.sessionStorage.setItem(ssoReturnKey, '/trips');
  const store = createSessionStore();
  store.signIn(other);
  const page = await mount(signedIn, [], '/sign-in/complete', store);
  expect(page.navigate).toHaveBeenCalledWith('/trips', true);
  expect(window.sessionStorage.getItem(ssoReturnKey)).toBeNull();
  expect(page.api.complete).not.toHaveBeenCalled();
  expect(store.getCustomerId()).toBe('c-2');
});

test('reads the profile fields the way local registration does', () => {
  const form = new FormData();
  form.set('phone.dialCode', '+84 VN');
  form.set('phone.number', ' 91 23 ');
  form.set('passportNumber', '  ');
  expect(readProfile(form)).toEqual({
    phone: { dialCode: '+84', number: '9123' },
    countryOfResidence: '',
    birthday: '',
    passportNumber: null,
  });
});

test('the Google link keeps only a portal return path for the callback page', async () => {
  expect(returnToOf('/sign-in?returnTo=%2Ftrips')).toBe('/trips');
  expect(
    returnToOf('/sign-in?returnTo=https%3A%2F%2Fevil.example'),
  ).toBeUndefined();
  expect(returnToOf('/sign-in')).toBeUndefined();

  host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);
  await act(async () => {
    root.render(<GoogleSignIn href="/sign-in?returnTo=%2Ftrips" />);
  });
  const link = host.querySelector('a')!;
  expect(link.getAttribute('href')).toBe(
    '/api/auth/sso/google/authorization?returnTo=%2Ftrips',
  );
  expect(link.textContent).toBe('Continue with Google');
  link.addEventListener('click', (event) => event.preventDefault());
  link.click();
  expect(window.sessionStorage.getItem(ssoReturnKey)).toBe('/trips');

  await act(async () => {
    root.render(<GoogleSignIn href="/register" label="Sign up with Google" />);
  });
  host.querySelector('a')!.click();
  expect(window.sessionStorage.getItem(ssoReturnKey)).toBeNull();
});
