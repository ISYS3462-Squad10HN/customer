// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import {
  CompleteSignIn,
  providerReply,
  readProfile,
} from './CompleteSignInPage';
import { GoogleSignIn, returnToOf, ssoReturnKey } from './GoogleSignIn';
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

let host: HTMLDivElement | undefined;
let count = 0;
beforeEach(() => {
  window.sessionStorage.clear();
  window.history.replaceState(null, '', '/');
});
afterEach(() => host?.remove());

async function mount(
  completion: SsoCompletion,
  registrations: SsoRegistrationOutcome[] = [],
  query?: string,
) {
  // Each code is redeemed once per page load, so every test uses a new one.
  count += 1;
  const href =
    query ?? `/sign-in/complete?code=code-${count}&state=state-${count}`;
  window.history.replaceState(null, '', href);
  const api: SsoApi = {
    complete: vi.fn(async () => completion),
    register: vi.fn(async () => registrations.shift() ?? signedIn),
  };
  let current: { status: string } = { status: 'signed-out' };
  const session = {
    signIn: vi.fn(() => {
      current = { status: 'signed-in' };
    }),
    getSession: () => current as never,
  };
  const navigate = vi.fn();
  host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);
  await act(async () => {
    root.render(
      <CompleteSignIn
        href={href}
        api={api}
        session={session}
        navigate={navigate}
      />,
    );
  });
  const form = () => host!.querySelector('form')!;
  const field = (name: string) =>
    form().elements.namedItem(name) as HTMLInputElement | HTMLSelectElement;
  const submit = () =>
    act(async () => {
      form().requestSubmit();
    });
  return { api, session, navigate, form, field, submit, host: host! };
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
    `code-${count}`,
    `state-${count}`,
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
  const page = await mount({ kind });
  expect(page.host.querySelector('h1')!.textContent).toContain(title);
  expect(page.host.querySelector('[role="alert"]')).not.toBeNull();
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
  expect(page.api.register).toHaveBeenCalledWith('sealed', {
    phone: { dialCode: '+84', number: '912345678' },
    countryOfResidence: 'VN',
    birthday: '1999-04-02',
    passportNumber: null,
  });
  expect(page.session.signIn).toHaveBeenCalledWith(signedIn.session);
  expect(page.navigate).toHaveBeenCalledWith('/account', true);
});

test('a form that was already sent offers the way in instead of a dead end', async () => {
  const page = await mount(
    { kind: 'registration', registrationToken: 'sealed', missingFields: [] },
    [{ kind: 'account-exists' }],
  );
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

test('registration answers keep the form and never join accounts', async () => {
  const page = await mount(
    { kind: 'registration', registrationToken: 'sealed', missingFields: [] },
    [
      { kind: 'email-taken' },
      { kind: 'phone-taken' },
      { kind: 'invalid', errors: { birthday: 'Too old' } },
      { kind: 'unavailable' },
      { kind: 'expired' },
    ],
  );
  fill(page.field);

  await page.submit();
  expect(page.host.textContent).toContain('never joined automatically');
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
