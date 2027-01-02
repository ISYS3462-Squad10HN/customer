import {
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import { followPortalLink } from '../../app/navigation';
import type { ApiRequest } from '../../shared/http';
import { ErrorState, LoadingState } from '../../shared/ui/StateView';
import { ProfileFields, focusFirstError } from '../registration/RegisterPage';
import { readProfile } from '../registration/registrationRules';
import '../registration/registration.css';
import { AvatarField } from './AvatarField';
import { createProfileApi } from './profileApi';
import type { ProfileApi, ProfileOwner } from './profileApi';
import { createProfileFlow } from './profileFlow';
import type { ProfileFlow, ProfileState } from './profileFlow';
import './profile.css';

/** What the shell verified with Commerce, which owns membership. */
export type MembershipLabel =
  'standard' | 'premium' | 'loading' | 'unavailable';

const membershipText: Record<MembershipLabel, string> = {
  standard: 'Standard',
  premium: 'Premium',
  loading: 'Checking…',
  unavailable: 'Not available right now',
};

function PageLink({ href, children }: { href: string; children: string }) {
  return (
    <a href={href} onClick={(event) => followPortalLink(event, href)}>
      {children}
    </a>
  );
}

function ProfileForm({
  state,
  flow,
  upload,
  membership,
}: {
  state: Extract<ProfileState, { status: 'ready' }>;
  flow: ProfileFlow;
  upload: ProfileApi['upload'];
  membership: MembershipLabel;
}) {
  const form = useRef<HTMLFormElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const { profile, revision, errors, saving, problem, notice } = state;

  useEffect(() => focusFirstError(form.current, errors), [errors]);
  useLayoutEffect(() => {
    // New fields replaced the one that had the focus.
    if (revision > 0 && document.activeElement === document.body)
      button.current?.focus();
  }, [revision]);

  return (
    <>
      <AvatarField
        email={profile.email}
        avatarUrl={profile.avatarUrl}
        upload={upload}
      />
      <dl className="profile__account">
        <div>
          <dt>Email</dt>
          <dd>{profile.email}</dd>
        </div>
        <div>
          <dt>Signs in with</dt>
          <dd>{profile.authMethod === 'GOOGLE' ? 'Google' : 'Password'}</dd>
        </div>
        <div>
          <dt>Membership</dt>
          <dd>
            {membershipText[membership]} ·{' '}
            <PageLink href="/account/premium">See membership</PageLink>
          </dd>
        </div>
      </dl>
      {/* noValidate: our messages name the exact rule, and the server repeats every check.
          Not busy: the pending message below must be read while the request runs. */}
      <form
        className="registration"
        ref={form}
        method="post"
        noValidate
        onInput={flow.edited}
        onSubmit={(event) => {
          event.preventDefault();
          void flow.save(readProfile(new FormData(event.currentTarget)));
        }}
      >
        <p className="registration__hint">
          All fields are required except passport number.
        </p>
        {/* A new key fills the fields again. */}
        <ProfileFields key={revision} errors={errors} saved={profile} />
        {problem && (
          <p className="rs-status rs-status--error" role="alert">
            {problem}
          </p>
        )}
        {/* aria-disabled keeps keyboard focus here while the request is pending. */}
        <button
          className="rs-button rs-button--primary"
          type="submit"
          ref={button}
          aria-disabled={saving}
        >
          {saving ? 'Saving…' : 'Save changes'}
        </button>
        <div role="status">
          {saving ? (
            <span className="registration__live">Saving your changes.</span>
          ) : (
            notice && <p className="rs-status">{notice}</p>
          )}
        </div>
      </form>
    </>
  );
}

export function ProfileView({
  flow,
  upload,
  membership,
}: {
  flow: ProfileFlow;
  upload: ProfileApi['upload'];
  membership: MembershipLabel;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  const state = useSyncExternalStore(
    flow.subscribe,
    flow.getState,
    flow.getState,
  );
  useEffect(() => flow.open(), [flow]);

  return (
    <section className="portal-page rs-stay auth profile">
      <h1 ref={heading} tabIndex={-1}>
        Profile
      </h1>
      {state.status === 'loading' && (
        <LoadingState label="Loading your profile…" rows={6} />
      )}
      {state.status === 'disabled' && (
        <p>
          This page is currently unavailable.{' '}
          <PageLink href="/account">Go to Account</PageLink>
        </p>
      )}
      {state.status === 'unavailable' && (
        <ErrorState
          title="We couldn’t load your profile."
          action={
            <button
              type="button"
              className="rs-button"
              onClick={() => {
                // The button goes away while the profile loads.
                heading.current?.focus();
                void flow.reload();
              }}
            >
              Try again
            </button>
          }
        />
      )}
      {state.status === 'ready' && (
        <ProfileForm
          state={state}
          flow={flow}
          upload={upload}
          membership={membership}
        />
      )}
    </section>
  );
}

/** The signed-in customer's details (CP-PROFILE-S01, U01; #102). */
export function ProfilePage({
  request,
  owner,
  membership,
}: {
  request: ApiRequest;
  /** Give the page a new key when this changes. */
  owner: ProfileOwner;
  membership: MembershipLabel;
}) {
  const [api] = useState(() => createProfileApi(request, owner));
  const [flow] = useState(() => createProfileFlow(api));
  return (
    <ProfileView flow={flow} upload={api.upload} membership={membership} />
  );
}
