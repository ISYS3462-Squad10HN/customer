import {
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import type { InputHTMLAttributes, ReactNode } from 'react';
import { useOnline } from '../../shared/headless/useOnline';
import { OfflineState } from '../../shared/ui/StateView';
import { followPortalLink } from '../../app/navigation';
import { authSwitchHref, signInDestination } from '../../app/routes';
import { DialCodeField } from '../registration/DialCodeField';
import { AuthSwitch } from '../registration/RegisterPage';
import { ResendEmail } from '../registration/ResendActivation';
import { createRegistrationApi } from '../registration/registrationApi';
import type { RegistrationApi } from '../registration/registrationApi';
import '../registration/registration.css';
import './sign-in.css';
import { passwordResetEnabled } from '../password-reset/availability';
import { portalSession } from './session';
import { acrossTabs } from './sessionKeeper';
import { GoogleSignIn } from '../sso/GoogleSignIn';
import { TravelIcon } from '../../shared/ui/TravelGraphics';
import { googleSignInEnabled } from '../sso/availability';
import { createSignInApi } from './signInApi';
import { createSignInFlow } from './signInFlow';
import type { SignInFlow, SignInState } from './signInFlow';
import { readSignIn, signInFields } from './signInRules';
import type { SignInErrors, SignInField, SignInMethod } from './signInRules';

const registrationApi = createRegistrationApi();

function PortalAnchor({
  href,
  className,
  children,
}: {
  href: string;
  className?: string;
  children: ReactNode;
}) {
  return (
    <a
      href={href}
      className={className}
      onClick={(event) => followPortalLink(event, href)}
    >
      {children}
    </a>
  );
}

type FieldProps = InputHTMLAttributes<HTMLInputElement> & {
  name: SignInField;
  label: string;
  errors: SignInErrors;
  after?: ReactNode;
};

function Field({ name, label, errors, after, ...input }: FieldProps) {
  const id = useId();
  const error = errors[name];
  return (
    <div className="registration__field">
      <div className="rs-float auth__float">
        <input
          {...input}
          className="rs-field"
          placeholder=" "
          id={id}
          name={name}
          aria-invalid={error ? true : undefined}
          aria-describedby={error ? id + '-error' : undefined}
        />
        <label htmlFor={id}>{label}</label>
        {name !== 'password' && !error && (
          <span className="rs-tick" aria-hidden="true">
            ✓
          </span>
        )}
      </div>
      {error && (
        <p className="registration__error" id={id + '-error'}>
          {error}
        </p>
      )}
      {after}
    </div>
  );
}

function MethodChoice({
  method,
  onChange,
}: {
  method: SignInMethod;
  onChange: (method: SignInMethod) => void;
}) {
  return (
    <fieldset className="registration__group auth__methods">
      <legend>Sign in with</legend>
      <div className="auth__method-options" data-method={method}>
        {(['email', 'phone'] as const).map((value) => (
          <label key={value} className="auth__method">
            <input
              type="radio"
              name="method"
              value={value}
              checked={method === value}
              onChange={() => onChange(value)}
            />
            <TravelIcon name={value === 'email' ? 'inbox' : 'phone'} />
            <span>{value === 'email' ? 'Email' : 'Phone number'}</span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}

export function SignInForm({
  state,
  onSubmit,
  defaultMethod = 'email',
  registerHref = '/register',
  forgotHref = '/forgot-password',
  destination,
  sso,
  resendApi = registrationApi,
}: {
  state: Exclude<SignInState, { status: 'signed-in' }>;
  onSubmit: (form: HTMLFormElement) => void;
  defaultMethod?: SignInMethod;
  registerHref?: string;
  forgotHref?: string;
  /** Title of the page that asked for this sign-in. */
  destination?: string;
  /** Continue with Google, when the build enables it. */
  sso?: ReactNode;
  resendApi?: Pick<RegistrationApi, 'resendActivation'>;
}) {
  const [method, setMethod] = useState<SignInMethod>(defaultMethod);
  const methodFields = useRef<HTMLDivElement>(null);
  const previousHeight = useRef<number | undefined>(undefined);
  const heightAnimation = useRef<Animation | undefined>(undefined);
  const form = useRef<HTMLFormElement>(null);
  const submitting = state.status === 'submitting';
  const online = useOnline();
  const offlineNotice = useId();
  const errors = state.status === 'editing' ? state.errors : {};
  const message = state.status === 'editing' ? state.message : undefined;
  // The answer belongs to the identifier that was sent, also when it changes while the answer is
  // pending. Then another sign-in decides whether an activation email can be asked for.
  const [changed, setChanged] = useState(false);
  const inactive =
    state.status === 'editing' && !changed ? state.inactive : undefined;

  function changeMethod(next: SignInMethod) {
    setChanged(true);
    previousHeight.current =
      methodFields.current?.getBoundingClientRect().height;
    setMethod(next);
  }

  useLayoutEffect(() => {
    const fields = methodFields.current;
    const from = previousHeight.current;
    previousHeight.current = undefined;
    heightAnimation.current?.cancel();
    if (
      !fields ||
      from === undefined ||
      typeof fields.animate !== 'function' ||
      !window.matchMedia?.('(prefers-reduced-motion: no-preference)').matches
    )
      return;
    fields.firstElementChild?.animate(
      [
        { opacity: 0.55, transform: 'translateY(3px)' },
        { opacity: 1, transform: 'none' },
      ],
      { duration: 180, easing: 'ease-out' },
    );
    const to = fields.getBoundingClientRect().height;
    if (Math.abs(to - from) < 1) return;
    heightAnimation.current = fields.animate(
      [
        { blockSize: `${from}px`, overflow: 'clip' },
        { blockSize: `${to}px`, overflow: 'clip' },
      ],
      { duration: 250, easing: 'cubic-bezier(0.22, 0.68, 0.26, 1)' },
    );
    return () => heightAnimation.current?.cancel();
  }, [method]);

  useEffect(() => {
    if (state.status !== 'editing') return;
    const first = signInFields.find((field) => state.errors[field]);
    const control = first && form.current?.elements.namedItem(first);
    if (control instanceof HTMLElement) control.focus();
  }, [state]);

  return (
    <section className="portal-page rs-stay auth">
      <h1>Sign in</h1>
      <p className="auth__lead">
        {destination && (
          <>
            To open <strong>{destination}</strong>, sign in first.{' '}
          </>
        )}
        Use the email or phone number of your RoomScanner account.
      </p>
      <form
        className="registration"
        ref={form}
        method="post"
        noValidate
        aria-busy={submitting}
        onSubmit={(event) => {
          event.preventDefault();
          if (!online || submitting) return;
          setChanged(false);
          onSubmit(event.currentTarget);
        }}
      >
        <MethodChoice method={method} onChange={changeMethod} />
        <div
          className="auth__method-fields"
          ref={methodFields}
          onChange={() => setChanged(true)}
        >
          <div key={method}>
            {method === 'email' ? (
              <Field
                name="email"
                label="Email"
                type="email"
                autoComplete="username"
                required
                errors={errors}
              />
            ) : (
              <div className="registration__phone">
                <DialCodeField errors={errors} />
                <Field
                  name="phone.number"
                  label="Phone number"
                  type="tel"
                  autoComplete="tel-national"
                  pattern="\s*(?:[0-9]\s*){1,12}"
                  required
                  errors={errors}
                />
              </div>
            )}
          </div>
        </div>
        <Field
          name="password"
          label="Password"
          type="password"
          autoComplete="current-password"
          required
          errors={errors}
          after={
            passwordResetEnabled() && (
              <PortalAnchor href={forgotHref} className="auth__link">
                Forgot your password?
              </PortalAnchor>
            )
          }
        />
        {message && (
          <p className="rs-status rs-status--error" role="alert">
            {message}
          </p>
        )}
        {!online && (
          <div id={offlineNotice}>
            <OfflineState>
              Reconnect to sign in. Your entries stay here.
            </OfflineState>
          </div>
        )}
        <button
          className="rs-button rs-button--primary"
          type="submit"
          aria-disabled={submitting || !online}
          aria-describedby={!online ? offlineNotice : undefined}
        >
          <span
            className="rs-pending-label"
            data-pending={submitting || undefined}
          >
            {submitting ? 'Signing in…' : 'Sign in'}
          </span>
        </button>
      </form>
      <span className="rs-visually-hidden" role="status">
        {submitting ? 'Signing you in.' : ''}
      </span>
      {/* Outside the form above, because a phone sign-in gets a form of its own here. */}
      {inactive && (
        <div className="auth__resend">
          <ResendEmail api={resendApi} email={inactive.email} />
        </div>
      )}
      {sso}
      <AuthSwitch>
        New to RoomScanner?{' '}
        <PortalAnchor href={registerHref}>Create an account</PortalAnchor>
      </AuthSwitch>
      <p className="auth__switch">
        <PortalAnchor href="/search">Continue browsing stays</PortalAnchor>
      </p>
    </section>
  );
}

export function SignInView({
  flow,
  registerHref,
  forgotHref,
  destination,
  sso,
  resendApi,
}: {
  flow: SignInFlow;
  registerHref?: string;
  forgotHref?: string;
  destination?: string;
  sso?: ReactNode;
  resendApi?: Pick<RegistrationApi, 'resendActivation'>;
}) {
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  if (state.status === 'signed-in') {
    // The shell replaces this page with returnTo or Account straight away.
    return (
      <section className="portal-page rs-stay auth registration-result">
        <h1>Signed in</h1>
        <p role="status">
          <span className="rs-pulse auth__success" aria-hidden="true">
            ✓
          </span>{' '}
          Taking you to your page…
        </p>
      </section>
    );
  }
  return (
    <SignInForm
      state={state}
      onSubmit={(form) => void flow.submit(readSignIn(new FormData(form)))}
      destination={destination}
      registerHref={registerHref}
      forgotHref={forgotHref}
      sso={sso}
      resendApi={resendApi}
    />
  );
}

const api = createSignInApi(undefined, undefined, acrossTabs);

export function SignInPage({ href = '/sign-in' }: { href?: string }) {
  const [flow] = useState(() => createSignInFlow(api, portalSession));
  // Leaving the page abandons a pending attempt so it cannot sign in later.
  useEffect(() => () => flow.cancel(), [flow]);
  // The card still shows this form while it turns to registration, so only a sign-in address counts.
  const [address, setAddress] = useState(href);
  if (href !== address && href.startsWith('/sign-in')) setAddress(href);
  return (
    <SignInView
      flow={flow}
      destination={signInDestination(address)}
      registerHref={authSwitchHref('/register', address)}
      forgotHref={authSwitchHref('/forgot-password', address)}
      sso={googleSignInEnabled() ? <GoogleSignIn href={href} /> : undefined}
    />
  );
}
