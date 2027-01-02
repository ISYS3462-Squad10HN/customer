import { countryCodes, toDialCode } from './countries';

/** Request body of registerLocalCustomer in the pinned browser contract. */
export type LocalRegistration = {
  email: string;
  phone: { dialCode: string; number: string };
  countryOfResidence: string;
  birthday: string;
  passportNumber: string | null;
  password: string;
  repeatPassword: string;
};

/** What an SSO registration adds (CP-REG-U02) and what a customer can change later (#102). */
export type ProfileDetails = Pick<
  LocalRegistration,
  'phone' | 'countryOfResidence' | 'birthday' | 'passportNumber'
>;

// The same names the API uses in ApiError details, in the order the form shows them.
export const registrationFields = [
  'email',
  'password',
  'repeatPassword',
  'phone.dialCode',
  'phone.number',
  'countryOfResidence',
  'birthday',
  'passportNumber',
] as const;
export type RegistrationField = (typeof registrationFields)[number];
export type FieldErrors = Partial<Record<RegistrationField, string>>;

/** The sign-up form asks for these one step at a time. */
export const registrationSteps: readonly {
  title: string;
  fields: readonly RegistrationField[];
}[] = [
  {
    title: 'Email and password',
    fields: ['email', 'password', 'repeatPassword'],
  },
  {
    title: 'Phone and country',
    fields: ['phone.dialCode', 'phone.number', 'countryOfResidence'],
  },
  { title: 'About you', fields: ['birthday', 'passportNumber'] },
];

/** The first field of a step with a problem. */
export function problemIn(step: number, errors: FieldErrors) {
  return registrationSteps[step]!.fields.find((field) => errors[field]);
}

/** The first step with a problem, or -1. */
export function stepWithError(errors: FieldErrors) {
  return registrationSteps.findIndex((_, step) => problemIn(step, errors));
}

/** Checks one step again and keeps what the server said about the others. */
export function recheckStep(
  step: number,
  input: LocalRegistration,
  previous: FieldErrors,
): FieldErrors {
  const errors = { ...previous };
  const found = validateRegistration(input);
  for (const field of registrationSteps[step]!.fields) {
    errors[field] = found[field];
  }
  return errors;
}

export function isRegistrationField(
  value: unknown,
): value is RegistrationField {
  return registrationFields.some((field) => field === value);
}

function text(form: FormData, name: RegistrationField) {
  const value = form.get(name);
  return typeof value === 'string' ? value : '';
}

export function readProfile(form: FormData): ProfileDetails {
  return {
    phone: {
      dialCode: toDialCode(text(form, 'phone.dialCode')),
      // People often group digits. Only spaces are dropped; anything else is an error.
      number: text(form, 'phone.number').replace(/\s/g, ''),
    },
    countryOfResidence: text(form, 'countryOfResidence'),
    birthday: text(form, 'birthday'),
    passportNumber: text(form, 'passportNumber').trim() || null,
  };
}

export function readRegistration(form: FormData): LocalRegistration {
  return {
    email: text(form, 'email').trim(),
    ...readProfile(form),
    // Passwords are sent exactly as typed.
    password: text(form, 'password'),
    repeatPassword: text(form, 'repeatPassword'),
  };
}

function isCalendarDate(value: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const time = Date.parse(value + 'T00:00:00Z');
  return (
    Number.isFinite(time) && new Date(time).toISOString().slice(0, 10) === value
  );
}

/** Today's date where the customer is, as an ISO date. */
export function localToday(now = new Date()) {
  const part = (value: number) => String(value).padStart(2, '0');
  return `${now.getFullYear()}-${part(now.getMonth() + 1)}-${part(now.getDate())}`;
}

/** CP-REG-M02. */
export function emailError(email: string) {
  return email.length > 254 ||
    !/^[A-Za-z0-9_-]+@[A-Za-z0-9_-]+(\.[A-Za-z0-9_-]+)+$/.test(email)
    ? 'Enter an email like name@example.com. Before the @, use only letters, numbers, hyphens and underscores.'
    : undefined;
}

/** CP-REG-M01, for registration and password reset. */
export function newPasswordErrors(password: string, repeatPassword: string) {
  const errors: Pick<FieldErrors, 'password' | 'repeatPassword'> = {};
  if (
    password.length > 128 ||
    !/^(?=.*[A-Z])(?=.*[0-9])(?=.*[^A-Za-z0-9]).{8,}$/.test(password)
  ) {
    errors.password =
      'Use 8 to 128 characters with an uppercase letter, a number and a special character.';
  }
  if (!repeatPassword || repeatPassword !== password) {
    errors.repeatPassword = 'Enter the same password again.';
  }
  return errors;
}

/** The same rules wherever these fields appear. */
export function validateProfile(
  input: ProfileDetails,
  today = localToday(),
): FieldErrors {
  const errors: FieldErrors = {};
  if (!/^\+[1-9][0-9]{0,3}$/.test(input.phone.dialCode)) {
    errors['phone.dialCode'] = input.phone.dialCode
      ? 'Enter a country code like +247: a + and 1 to 4 digits.'
      : 'Choose or enter your phone’s country code.';
  }
  if (!/^[0-9]{1,12}$/.test(input.phone.number)) {
    errors['phone.number'] = 'Enter 1 to 12 digits, without the country code.';
  }
  if (!countryCodes.includes(input.countryOfResidence)) {
    errors.countryOfResidence = 'Select your country of residence.';
  }
  if (!isCalendarDate(input.birthday) || input.birthday > today) {
    errors.birthday = 'Enter a real date that is not in the future.';
  }
  if (input.passportNumber && [...input.passportNumber].length > 64) {
    errors.passportNumber = 'Use at most 64 characters, or leave this empty.';
  }
  return errors;
}

/**
 * Early feedback for CP-REG-S01, S04 and M01-M04. Identity repeats every check, because a direct
 * request can skip this form.
 */
export function validateRegistration(
  input: LocalRegistration,
  today = localToday(),
): FieldErrors {
  const errors: FieldErrors = {};
  const email = emailError(input.email);
  if (email) errors.email = email;
  return {
    ...errors,
    ...validateProfile(input, today),
    ...newPasswordErrors(input.password, input.repeatPassword),
  };
}
