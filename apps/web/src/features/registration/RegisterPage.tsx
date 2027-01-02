import {
  useEffect,
  useId,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import type { FormEvent, InputHTMLAttributes, ReactNode } from 'react';
import { followPortalLink } from '../../app/navigation';
import { rememberDestination } from '../../app/returnDestination';
import { CountryFlag, DialCodeField } from './DialCodeField';
import { FieldShell, describedBy } from './FieldShell';
import { countries, dialOption } from './countries';
import { GoogleSignIn } from '../sso/GoogleSignIn';
import { googleSignInEnabled } from '../sso/availability';
import { createRegistrationApi } from './registrationApi';
import { createRegistrationFlow } from './registrationFlow';
import type { RegistrationFlow, RegistrationState } from './registrationFlow';
import {
  localToday,
  readRegistration,
  registrationFields,
} from './registrationRules';
import type {
  FieldErrors,
  ProfileDetails,
  RegistrationField,
} from './registrationRules';
import './registration.css';

export function SignInLink({
  href = '/sign-in',
  className,
  children,
}: {
  href?: string;
  className?: string;
  children: ReactNode;
}) {
  return (
    <a
      className={className}
      href={href}
      onClick={(event) => followPortalLink(event, href)}
    >
      {children}
    </a>
  );
}

/** Separates a form from the link to the other account page, as on common travel sites. */
export function AuthSwitch({ children }: { children: ReactNode }) {
  return (
    <>
      <hr className="auth__divider" />
      <p className="auth__switch">{children}</p>
    </>
  );
}

/** Moves to the first problem in form order, so keyboard and screen-reader users land on it. */
export function focusFirstError(
  form: Pick<HTMLFormElement, 'elements'> | null,
  errors: FieldErrors,
) {
  const first = registrationFields.find((field) => errors[field]);
  const control = first && form?.elements.namedItem(first);
  if (control && 'focus' in control) (control as HTMLElement).focus();
}

type TextFieldProps = InputHTMLAttributes<HTMLInputElement> & {
  name: RegistrationField;
  label: string;
  hint?: string;
  errors: FieldErrors;
};

export function TextField({
  name,
  label,
  hint,
  errors,
  ...input
}: TextFieldProps) {
  const id = useId();
  const error = errors[name];
  return (
    <FieldShell id={id} label={label} hint={hint} error={error}>
      <input
        {...input}
        className="rs-field"
        id={id}
        name={name}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy(id, hint, error)}
      />
    </FieldShell>
  );
}

function CountryField({
  errors,
  saved = '',
}: {
  errors: FieldErrors;
  saved?: string;
}) {
  const id = useId();
  const hint = 'This can differ from your phone’s country code.';
  const error = errors.countryOfResidence;
  const select = useRef<HTMLSelectElement>(null);
  const [country, setCountry] = useState(saved);
  useEffect(() => {
    if (select.current) setCountry(select.current.value);
  }, []);
  return (
    <FieldShell id={id} label="Country of residence" hint={hint} error={error}>
      <div
        className="residence-country"
        data-selected={country ? true : undefined}
      >
        {country && <CountryFlag code={country} />}
        <select
          className="rs-field"
          ref={select}
          id={id}
          name="countryOfResidence"
          autoComplete="country"
          defaultValue={saved}
          required
          aria-invalid={error ? true : undefined}
          aria-describedby={describedBy(id, hint, error)}
          onChange={(event) => setCountry(event.currentTarget.value)}
        >
          <option value="" disabled>
            Select a country
          </option>
          {countries.map(({ code, name }) => (
            <option key={code} value={code}>
              <CountryFlag code={code} />
              {name}
            </option>
          ))}
        </select>
      </div>
    </FieldShell>
  );
}

/** Phone, residence, birthday and passport, empty or with the values saved in the account. */
export function ProfileFields({
  errors,
  saved,
}: {
  errors: FieldErrors;
  saved?: ProfileDetails;
}) {
  return (
    <>
      <fieldset className="registration__group">
        <legend>Phone</legend>
        <PhoneFields errors={errors} saved={saved} />
      </fieldset>
      <PersonalFields errors={errors} saved={saved} />
    </>
  );
}

type ProfileFieldProps = { errors: FieldErrors; saved?: ProfileDetails };

function PhoneFields({ errors, saved }: ProfileFieldProps) {
  return (
    <div className="registration__phone">
      <DialCodeField
        errors={errors}
        initial={
          saved && dialOption(saved.phone.dialCode, saved.countryOfResidence)
        }
      />
      <TextField
        name="phone.number"
        label="Phone number"
        type="tel"
        autoComplete="tel-national"
        defaultValue={saved?.phone.number}
        required
        errors={errors}
      />
    </div>
  );
}

function PersonalFields({ errors, saved }: ProfileFieldProps) {
  return (
    <>
      <CountryField errors={errors} saved={saved?.countryOfResidence} />
      <TextField
        name="birthday"
        label="Date of birth"
        type="date"
        autoComplete="bday"
        max={localToday()}
        defaultValue={saved?.birthday}
        required
        errors={errors}
      />
      <TextField
        name="passportNumber"
        label="Passport number (optional)"
        autoComplete="off"
        defaultValue={saved?.passportNumber ?? undefined}
        errors={errors}
      />
    </>
  );
}

export function RegistrationForm({
  state,
  onSubmit,
  signInHref,
  sso,
}: {
  signInHref?: string;
  state: Exclude<RegistrationState, { status: 'created' }>;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  /** Continue with Google, when the build enables it. */
  sso?: ReactNode;
}) {
  const form = useRef<HTMLFormElement>(null);
  const submitting = state.status === 'submitting';
  const errors = state.status === 'editing' ? state.errors : {};
  const message = state.status === 'editing' ? state.message : undefined;

  useEffect(() => {
    if (state.status === 'editing') focusFirstError(form.current, state.errors);
  }, [state]);

  return (
    <section className="portal-page rs-stay auth">
      <h1>Create account</h1>
      <p className="auth__lead">
        Book stays and manage your trips in one place.
      </p>
      {/* noValidate: our messages name the exact rule, and the server repeats every check. */}
      <form
        className="registration registration--signup"
        ref={form}
        method="post"
        onSubmit={onSubmit}
        noValidate
        aria-busy={submitting}
      >
        <p className="registration__hint">
          All fields are required except passport number.
        </p>
        <fieldset className="registration__group signup-group">
          <legend>Contact details</legend>
          <div className="signup-group__fields">
            <TextField
              name="email"
              label="Email"
              hint="We’ll send your activation link here."
              type="email"
              autoComplete="email"
              required
              errors={errors}
            />
            <PhoneFields errors={errors} />
          </div>
        </fieldset>
        <fieldset className="registration__group signup-group signup-group--personal">
          <legend>Personal details</legend>
          <div className="signup-group__fields">
            <PersonalFields errors={errors} />
          </div>
        </fieldset>
        <fieldset className="registration__group signup-group signup-group--password">
          <legend>Password</legend>
          <div className="signup-group__fields">
            <TextField
              name="password"
              label="Password"
              hint="At least 8 characters, with an uppercase letter, a number and a special character."
              type="password"
              autoComplete="new-password"
              required
              errors={errors}
            />
            <TextField
              name="repeatPassword"
              label="Repeat password"
              type="password"
              autoComplete="new-password"
              required
              errors={errors}
            />
          </div>
        </fieldset>
        {message && (
          <p className="rs-status rs-status--error" role="alert">
            {message}
          </p>
        )}
        {/* aria-disabled keeps keyboard focus here while the request is pending. */}
        <button
          className="rs-button rs-button--primary"
          type="submit"
          aria-disabled={submitting}
        >
          {submitting ? 'Creating account…' : 'Create account'}
        </button>
      </form>
      {/* Outside the busy form, so the pending message is read while the request runs. */}
      <p className="registration__live" role="status">
        {submitting ? 'Creating your account.' : ''}
      </p>
      {sso}
      <AuthSwitch>
        Already have an account?{' '}
        <SignInLink href={signInHref}>Sign in</SignInLink>
      </AuthSwitch>
    </section>
  );
}

export function RegistrationCreated({
  email,
  emailSent,
  signInHref,
}: {
  email: string;
  emailSent: boolean;
  signInHref?: string;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    heading.current?.focus();
  }, []);
  return (
    <section className="portal-page rs-stay auth registration-result">
      <h1 ref={heading} tabIndex={-1}>
        {emailSent ? 'Check your email' : 'Account created'}
      </h1>
      {emailSent ? (
        <p>
          We sent an activation link to <strong>{email}</strong>. Open it within
          24 hours to activate your account.
        </p>
      ) : (
        <p>
          Your activation email to <strong>{email}</strong> has not been sent
          yet. We’ll keep trying, so you don’t need to register again.
        </p>
      )}
      <p>
        You can <SignInLink href={signInHref}>sign in</SignInLink> after
        activating your account.
      </p>
    </section>
  );
}

export function RegistrationView({
  flow,
  signInHref,
  sso,
}: {
  signInHref?: string;
  flow: RegistrationFlow;
  sso?: ReactNode;
}) {
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  if (state.status === 'created') {
    return (
      <RegistrationCreated
        email={state.email}
        emailSent={state.emailSent}
        signInHref={signInHref}
      />
    );
  }
  return (
    <RegistrationForm
      state={state}
      onSubmit={(event) => {
        event.preventDefault();
        // Before the answer, which can get lost after the account was created.
        rememberDestination(signInHref ?? '/sign-in');
        void flow.submit(readRegistration(new FormData(event.currentTarget)));
      }}
      sso={sso}
      signInHref={signInHref}
    />
  );
}

const api = createRegistrationApi();

export function RegisterPage({
  signInHref = '/sign-in',
}: { signInHref?: string } = {}) {
  const [flow] = useState(() => createRegistrationFlow(api));
  return (
    <RegistrationView
      flow={flow}
      signInHref={signInHref}
      sso={
        googleSignInEnabled() ? (
          <GoogleSignIn href={signInHref} label="Sign up with Google" />
        ) : undefined
      }
    />
  );
}
