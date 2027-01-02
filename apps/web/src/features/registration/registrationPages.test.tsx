import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { ActivatePage, ActivationView, linkToken } from './ActivatePage';
import {
  RegisterPage,
  RegistrationView,
  focusFirstError,
} from './RegisterPage';
import type {
  ActivationState,
  Flow,
  RegistrationState,
} from './registrationFlow';

function still<State>(state: State): Flow<State> {
  return { getState: () => state, subscribe: () => () => undefined };
}

function registration(state: RegistrationState) {
  return renderToStaticMarkup(
    <RegistrationView flow={{ ...still(state), submit: vi.fn() }} />,
  );
}

function activation(state: ActivationState) {
  return renderToStaticMarkup(
    <ActivationView
      flow={{ ...still(state), activate: vi.fn() }}
      resend={{ ...still({ status: 'editing' }), resend: vi.fn() }}
    />,
  );
}

test('CP-REG-S01: shows every required field with a label and autofill hint', () => {
  const markup = renderToStaticMarkup(<RegisterPage />);
  for (const name of [
    'email',
    'phone.dialCode',
    'phone.number',
    'countryOfResidence',
    'birthday',
    'password',
    'repeatPassword',
  ]) {
    expect(markup).toMatch(
      new RegExp(`<(input|select)[^>]*name="${name}"[^>]*>`),
    );
  }
  expect(markup).toContain('Passport number (optional)');
  expect(markup.match(/autoComplete="new-password"/gi)).toHaveLength(2);
  expect(markup).toMatch(
    /<option value="VN"><img [^>]*src="\/flags\/vn\.svg"[^>]*\/>Vietnam<\/option>/,
  );
  expect(markup).not.toContain('aria-invalid');
});

test('connects an error message to its field', () => {
  const markup = registration({
    status: 'editing',
    errors: { email: 'Bad email', countryOfResidence: 'Pick one' },
    message: 'Try again.',
  });
  const id = /<p class="registration__error" id="([^"]+)">Bad email/.exec(
    markup,
  )?.[1];
  expect(id).toBeTruthy();
  expect(markup).toMatch(
    new RegExp(`aria-invalid="true" aria-describedby="[^"]*${id}"`),
  );
  expect(markup).toContain('role="alert">Try again.');
});

test('keeps the pending button focusable and announces progress', () => {
  const markup = registration({ status: 'submitting' });
  expect(markup).toContain('aria-disabled="true">Creating account…');
  // After the busy form, so the message is read while the request runs.
  expect(markup).toContain(
    '</form><p class="registration__live" role="status">Creating your account.</p>',
  );
});

test('says an activation email was sent only when it was', () => {
  const email = 'synthetic_user@example.com';
  expect(registration({ status: 'created', email, emailSent: true })).toContain(
    'Check your email',
  );
  const delayed = registration({ status: 'created', email, emailSent: false });
  expect(delayed).toContain('has not been sent');
  expect(delayed).not.toContain('We sent');
});

test('moves focus to the first problem in form order', () => {
  const focus = vi.fn();
  const namedItem = vi.fn(() => ({ focus }));
  const form = { elements: { namedItem } } as unknown as HTMLFormElement;
  focusFirstError(form, {});
  expect(namedItem).not.toHaveBeenCalled();
  focusFirstError(form, { password: 'Weak', 'phone.number': 'Digits' });
  expect(namedItem).toHaveBeenCalledExactlyOnceWith('phone.number');
  expect(focus).toHaveBeenCalledOnce();
  focusFirstError(null, { email: 'Bad' });
});

test('reads the token only from the part of the link that is never sent to a server', () => {
  expect(linkToken('/activate#token=A.abc-_1')).toBe('A.abc-_1');
  expect(linkToken('/activate?token=A.abc')).toBeNull();
  expect(linkToken('/activate#token=')).toBeNull();
});

test('waits for a click before using a single-use link', () => {
  expect(
    renderToStaticMarkup(<ActivatePage href="/activate#token=A.abc" />),
  ).toContain('>Activate account</button>');
  expect(renderToStaticMarkup(<ActivatePage href="/activate" />)).toContain(
    'Link not recognised',
  );
});

test.each<[ActivationState, string]>([
  [{ status: 'activating' }, 'role="status">Activating your account.'],
  [{ status: 'ready', message: 'Try again.' }, 'role="alert">Try again.'],
  [{ status: 'activated' }, 'Account activated'],
  [{ status: 'gone' }, 'expired or was already used'],
])('renders activation state %j', (state, text) => {
  expect(activation(state)).toContain(text);
});

test('CP-REG-S03: offers a new link only when the old one cannot be used', () => {
  expect(activation({ status: 'gone' })).toContain('>Send new link</button>');
  expect(activation({ status: 'malformed' })).toContain('>Send new link<');
  expect(activation({ status: 'ready' })).not.toContain('Send new link');
  expect(activation({ status: 'activated' })).not.toContain('Send new link');
});

test('links an existing customer to sign-in below the registration form', () => {
  const markup = renderToStaticMarkup(<RegisterPage />);
  // The pending message follows the busy form, so it is read while the request runs.
  expect(markup).toMatch(
    /<\/form><p class="registration__live" role="status"><\/p><hr class="auth__divider"\/><p class="auth__switch">Already have an account\? <a href="\/sign-in">Sign in<\/a>/,
  );
});
