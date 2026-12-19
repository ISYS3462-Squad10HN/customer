import {
  useEffect,
  useId,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import type { FormEvent, InputHTMLAttributes, ReactNode } from 'react';
import { followPortalLink } from '../../app/navigation';
import { countries } from './countries';
import { createRegistrationApi } from './registrationApi';
import { createRegistrationFlow } from './registrationFlow';
import type { RegistrationFlow, RegistrationState } from './registrationFlow';
import {
  localToday,
  readRegistration,
  registrationFields,
} from './registrationRules';
import type { FieldErrors, RegistrationField } from './registrationRules';
import './registration.css';

export function SignInLink({ children }: { children: ReactNode }) {
  return (
    <a href="/sign-in" onClick={(event) => followPortalLink(event, '/sign-in')}>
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

function FieldShell({
  id,
  label,
  hint,
  error,
  children,
}: {
  id: string;
  label: string;
  hint?: string;
  error?: string;
  children: ReactNode;
}) {
  return (
    <div className="registration__field">
      <label htmlFor={id}>{label}</label>
      {hint && (
        <p className="registration__hint" id={id + '-hint'}>
          {hint}
        </p>
      )}
      {children}
      {error && (
        <p className="registration__error" id={id + '-error'}>
          {error}
        </p>
      )}
    </div>
  );
}

function describedBy(id: string, hint?: string, error?: string) {
  const ids = [hint && id + '-hint', error && id + '-error'].filter(Boolean);
  return ids.length > 0 ? ids.join(' ') : undefined;
}

type TextFieldProps = InputHTMLAttributes<HTMLInputElement> & {
  name: RegistrationField;
  label: string;
  hint?: string;
  errors: FieldErrors;
};

function TextField({ name, label, hint, errors, ...input }: TextFieldProps) {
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

function CountryField({ errors }: { errors: FieldErrors }) {
  const id = useId();
  const hint = 'This can differ from your phone’s country code.';
  const error = errors.countryOfResidence;
  return (
    <FieldShell id={id} label="Country of residence" hint={hint} error={error}>
      <select
        className="rs-field"
        id={id}
        name="countryOfResidence"
        autoComplete="country"
        defaultValue=""
        required
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy(id, hint, error)}
      >
        <option value="" disabled>
          Select a country
        </option>
        {countries.map(({ code, name }) => (
          <option key={code} value={code}>
            {name}
          </option>
        ))}
      </select>
    </FieldShell>
  );
}

export function RegistrationForm({
  state,
  onSubmit,
}: {
  state: Exclude<RegistrationState, { status: 'created' }>;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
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
        Book stays in Japan and South Korea with one RoomScanner account.
      </p>
      {/* noValidate: our messages name the exact rule, and the server repeats every check. */}
      <form
        className="registration"
        ref={form}
        method="post"
        onSubmit={onSubmit}
        noValidate
        aria-busy={submitting}
      >
        <p className="registration__hint">
          All fields are required except passport number.
        </p>
        <TextField
          name="email"
          label="Email"
          hint="We’ll send your activation link here."
          type="email"
          autoComplete="email"
          required
          errors={errors}
        />
        <fieldset className="registration__group">
          <legend>Phone</legend>
          <div className="registration__phone">
            <TextField
              name="phone.dialCode"
              label="Country code"
              type="tel"
              autoComplete="tel-country-code"
              placeholder="+84"
              required
              errors={errors}
            />
            <TextField
              name="phone.number"
              label="Phone number"
              type="tel"
              autoComplete="tel-national"
              required
              errors={errors}
            />
          </div>
        </fieldset>
        <CountryField errors={errors} />
        <TextField
          name="birthday"
          label="Date of birth"
          type="date"
          autoComplete="bday"
          max={localToday()}
          required
          errors={errors}
        />
        <TextField
          name="passportNumber"
          label="Passport number (optional)"
          autoComplete="off"
          errors={errors}
        />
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
        <p className="registration__live" role="status">
          {submitting ? 'Creating your account.' : ''}
        </p>
      </form>
      <AuthSwitch>
        Already have an account? <SignInLink>Sign in</SignInLink>
      </AuthSwitch>
    </section>
  );
}

export function RegistrationCreated({
  email,
  emailSent,
}: {
  email: string;
  emailSent: boolean;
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
      <p>You can sign in after activating your account.</p>
    </section>
  );
}

export function RegistrationView({ flow }: { flow: RegistrationFlow }) {
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  if (state.status === 'created') {
    return (
      <RegistrationCreated email={state.email} emailSent={state.emailSent} />
    );
  }
  return (
    <RegistrationForm
      state={state}
      onSubmit={(event) => {
        event.preventDefault();
        void flow.submit(readRegistration(new FormData(event.currentTarget)));
      }}
    />
  );
}

const api = createRegistrationApi();

export function RegisterPage() {
  const [flow] = useState(() => createRegistrationFlow(api));
  return <RegistrationView flow={flow} />;
}
