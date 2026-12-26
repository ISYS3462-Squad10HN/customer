import { toDialCode } from '../registration/countries';

/** Request body of createLocalSession: an email or a phone, never both. */
export type LocalLogin =
  | { email: string; password: string }
  | { phone: { dialCode: string; number: string }; password: string };

export type SignInMethod = 'email' | 'phone';

// The same names the API uses in ApiError details, in form order.
export const signInFields = [
  'email',
  'phone.dialCode',
  'phone.number',
  'password',
] as const;
export type SignInField = (typeof signInFields)[number];
export type SignInErrors = Partial<Record<SignInField, string>>;

export function isSignInField(value: unknown): value is SignInField {
  return signInFields.some((field) => field === value);
}

function text(form: FormData, name: string) {
  const value = form.get(name);
  return typeof value === 'string' ? value : '';
}

export function readSignInMethod(form: FormData): SignInMethod {
  return text(form, 'method') === 'phone' ? 'phone' : 'email';
}

export function readSignIn(form: FormData): LocalLogin {
  // Passwords are sent exactly as typed.
  const password = text(form, 'password');
  if (readSignInMethod(form) === 'phone') {
    return {
      phone: {
        dialCode: toDialCode(text(form, 'phone.dialCode')),
        number: text(form, 'phone.number').replace(/\s/g, ''),
      },
      password,
    };
  }
  return { email: text(form, 'email').trim(), password };
}

/**
 * Checks only that each value can be an identifier. Password rules are not repeated here: they
 * belong to registration, and a sign-in form must not hint at which part was wrong.
 */
export function validateSignIn(input: LocalLogin): SignInErrors {
  const errors: SignInErrors = {};
  if ('email' in input) {
    if (!/^[^\s@]+@[^\s@]+$/.test(input.email) || input.email.length > 254) {
      errors.email = 'Enter the email you registered with.';
    }
  } else {
    if (!/^\+[1-9][0-9]{0,3}$/.test(input.phone.dialCode)) {
      errors['phone.dialCode'] = input.phone.dialCode
        ? 'Enter a country code like +247: a + and 1 to 4 digits.'
        : 'Choose or enter your phone’s country code.';
    }
    if (!/^[0-9]{1,12}$/.test(input.phone.number)) {
      errors['phone.number'] =
        'Enter 1 to 12 digits, without the country code.';
    }
  }
  if (!input.password) errors.password = 'Enter your password.';
  return errors;
}
