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
import { ResendEmail } from './ResendActivation';
import { createRegistrationApi } from './registrationApi';
import type { RegistrationApi } from './registrationApi';
import { createRegistrationFlow } from './registrationFlow';
import type { RegistrationFlow, RegistrationState } from './registrationFlow';
import {
  localToday,
  readRegistration,
  problemIn,
  validateRegistration,
  registrationFields,
  registrationSteps,
  stepWithError,
} from './registrationRules';
import type {
  FieldErrors,
  ProfileDetails,
  RegistrationField,
} from './registrationRules';
import './registration.css';

const api = createRegistrationApi();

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

function focusField(
  form: Pick<HTMLFormElement, 'elements'> | null,
  field: RegistrationField,
) {
  const control = form?.elements.namedItem(field);
  if (control && 'focus' in control) (control as HTMLElement).focus();
}

/** Moves to the first problem in form order, so keyboard and screen-reader users land on it. */
export function focusFirstError(
  form: Pick<HTMLFormElement, 'elements'> | null,
  errors: FieldErrors,
) {
  const first = registrationFields.find((field) => errors[field]);
  if (first) focusField(form, first);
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
      <BirthdayAndPassport errors={errors} saved={saved} />
    </>
  );
}

function BirthdayAndPassport({ errors, saved }: ProfileFieldProps) {
  return (
    <>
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

/** Shows how far the form is. Decorative: the legend of each step says the same in text. */
function StepProgress({ step }: { step: number }) {
  return (
    <div className="signup-progress" aria-hidden="true">
      {registrationSteps.map(({ title }, index) => (
        <span
          key={title}
          data-state={index < step ? 'done' : index === step ? 'now' : 'next'}
        />
      ))}
    </div>
  );
}

function Step({
  index,
  step,
  children,
}: {
  index: number;
  step: number;
  children: ReactNode;
}) {
  // Hidden steps stay in the form, so their entries are kept and sent with the last step.
  return (
    <fieldset
      className="registration__group signup-step"
      hidden={index !== step}
    >
      <legend>
        <span className="signup-step__count">
          Step {index + 1} of {registrationSteps.length}
        </span>{' '}
        {registrationSteps[index]!.title}
      </legend>
      <div className="signup-step__fields">{children}</div>
    </fieldset>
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
  /** Runs once the last step is complete. */
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  /** Continue with Google, when the build enables it. */
  sso?: ReactNode;
}) {
  const form = useRef<HTMLFormElement>(null);
  const [answered, setAnswered] = useState(state);
  const [step, setStep] = useState(() =>
    state.status === 'editing' ? Math.max(0, stepWithError(state.errors)) : 0,
  );
  const [errors, setErrors] = useState<FieldErrors>(
    state.status === 'editing' ? state.errors : {},
  );
  const [message, setMessage] = useState(
    state.status === 'editing' ? state.message : undefined,
  );
  // A new object moves focus once the step of its field is visible.
  const [focus, setFocus] = useState<{ field: RegistrationField }>();
  // Identity can refuse a field of an earlier step, such as an email that is already registered.
  if (answered !== state) {
    setAnswered(state);
    if (state.status === 'editing') {
      const first = stepWithError(state.errors);
      setErrors(state.errors);
      setMessage(state.message);
      if (first >= 0) {
        setStep(first);
        setFocus({ field: problemIn(first, state.errors)! });
      }
    }
  }
  // What Identity answered about, to tell a refused entry from a corrected one.
  const sent = useRef<FormData>(undefined);
  const submitting = state.status === 'submitting';
  const last = step === registrationSteps.length - 1;

  useEffect(() => {
    if (focus) focusField(form.current, focus.field);
  }, [focus]);

  function go(to: number) {
    setStep(to);
    setMessage(undefined);
    // The legend read with this field names the step.
    setFocus({ field: registrationSteps[to]!.fields[0]! });
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (submitting) return;
    const data = new FormData(event.currentTarget);
    const found = validateRegistration(readRegistration(data));
    const checked = { ...errors };
    for (const field of registrationSteps[step]!.fields) {
      // A refused entry keeps its message until it changes. Continuing with it is a new attempt.
      const refused =
        state.status === 'editing' &&
        data.get(field) === sent.current?.get(field)
          ? state.errors[field]
          : undefined;
      checked[field] = found[field] ?? refused;
    }
    setErrors(checked);
    const problem = problemIn(step, found);
    if (problem) setFocus({ field: problem });
    else if (last) {
      sent.current = data;
      onSubmit(event);
    } else go(step + 1);
  }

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
        onSubmit={submit}
        noValidate
        aria-busy={submitting}
      >
        <StepProgress step={step} />
        <Step index={0} step={step}>
          <TextField
            name="email"
            label="Email"
            hint="We’ll send your activation link here."
            type="email"
            autoComplete="email"
            required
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
        </Step>
        <Step index={1} step={step}>
          <PhoneFields errors={errors} />
          <CountryField errors={errors} />
        </Step>
        <Step index={2} step={step}>
          <BirthdayAndPassport errors={errors} />
        </Step>
        {message && (
          <p className="rs-status rs-status--error" role="alert">
            {message}
          </p>
        )}
        <div className="signup-actions">
          {/* aria-disabled keeps keyboard focus here while the request is pending. */}
          <button
            className="rs-button rs-button--primary"
            type="submit"
            aria-disabled={submitting}
          >
            {submitting
              ? 'Creating account…'
              : last
                ? 'Create account'
                : 'Continue'}
          </button>
          {step > 0 && (
            <button
              className="rs-button signup-actions__back"
              type="button"
              aria-disabled={submitting}
              onClick={() => {
                if (!submitting) go(step - 1);
              }}
            >
              Back
            </button>
          )}
        </div>
      </form>
      {/* Outside the busy form, so the pending message is read while the request runs. */}
      <p className="registration__live" role="status">
        {submitting ? 'Creating your account.' : ''}
      </p>
      {step === 0 && sso}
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
  resendApi = api,
}: {
  email: string;
  emailSent: boolean;
  signInHref?: string;
  resendApi?: Pick<RegistrationApi, 'resendActivation'>;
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
        {emailSent
          ? 'Didn’t get it? Check your spam folder first, then ask for another email.'
          : 'You can also ask for the email again.'}
      </p>
      <ResendEmail api={resendApi} email={email} />
      <p className="registration-result__next">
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
  resendApi,
}: {
  signInHref?: string;
  flow: RegistrationFlow;
  sso?: ReactNode;
  resendApi?: Pick<RegistrationApi, 'resendActivation'>;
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
        resendApi={resendApi}
      />
    );
  }
  return (
    <RegistrationForm
      state={state}
      onSubmit={(event) => {
        // Before the answer, which can get lost after the account was created.
        rememberDestination(signInHref ?? '/sign-in');
        void flow.submit(readRegistration(new FormData(event.currentTarget)));
      }}
      sso={sso}
      signInHref={signInHref}
    />
  );
}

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
