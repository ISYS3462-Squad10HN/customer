import { useEffect, useId, useRef, useState } from 'react';
import { waitMessage } from '../../shared/http';
import { avatarMaxBytes, avatarTypes } from './profileApi';
import type { ProfileApi, UploadOutcome } from './profileApi';

const tooLarge = 'This picture is larger than 5 MB. Choose a smaller one.';
const unreadable =
  'This file can’t be used. Choose another JPEG or PNG picture.';

function problemOf(outcome: Exclude<UploadOutcome, { kind: 'uploaded' }>) {
  switch (outcome.kind) {
    case 'too-large':
      return tooLarge;
    case 'unreadable':
      return unreadable;
    case 'limited':
      return waitMessage(outcome.retryAfter);
    case 'unknown':
      return outcome.avatarUrl
        ? 'We could not confirm that your picture was saved. This is the picture saved now. If it is not the new one, try again.'
        : 'We could not confirm that your picture was saved. Try again shortly.';
  }
}

/** The customer's picture, or their initial, and the control that replaces it (CP-PROFILE-M01). */
export function AvatarField({
  email,
  avatarUrl,
  upload,
}: {
  email: string;
  avatarUrl: string | null;
  upload: ProfileApi['upload'];
}) {
  const id = useId();
  const [uploaded, setUploaded] = useState<string>();
  /** A link that did not load, for example because it has expired. */
  const [failed, setFailed] = useState<string>();
  const [state, setState] = useState<{
    uploading?: boolean;
    problem?: string;
    notice?: string;
  }>({});
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  // Every link opens the newest picture, so either one will do.
  const shown = [uploaded, avatarUrl].find((link) => link && link !== failed);

  async function choose(input: HTMLInputElement) {
    const file = input.files?.[0];
    if (!file || state.uploading) return;
    if (!avatarTypes.includes(file.type) || file.size > avatarMaxBytes) {
      setState({
        problem: avatarTypes.includes(file.type) ? tooLarge : unreadable,
      });
    } else {
      setState({ uploading: true });
      const outcome = await upload(file);
      if (!mounted.current) return;
      if (outcome.kind === 'uploaded') {
        setUploaded(outcome.avatarUrl);
        setState({ notice: 'Your picture is saved.' });
      } else {
        if (outcome.kind === 'unknown' && outcome.avatarUrl)
          setUploaded(outcome.avatarUrl);
        setState({ problem: problemOf(outcome) });
      }
    }
    // The same file can be chosen again after a problem.
    input.value = '';
  }

  return (
    <div className="profile__avatar">
      {shown ? (
        <img
          className="profile__picture"
          src={shown}
          alt="Your profile picture"
          width={96}
          height={96}
          onError={() => setFailed(shown)}
        />
      ) : (
        <span className="profile__picture" aria-hidden="true">
          {email.charAt(0).toUpperCase()}
        </span>
      )}
      <div>
        <input
          className="rs-visually-hidden"
          id={id}
          type="file"
          accept={avatarTypes.join(',')}
          aria-describedby={id + '-hint'}
          aria-disabled={state.uploading}
          onClick={(event) => {
            if (state.uploading) event.preventDefault();
          }}
          onChange={(event) => void choose(event.currentTarget)}
        />
        <label className="rs-button" htmlFor={id}>
          {state.uploading
            ? 'Saving picture…'
            : uploaded || avatarUrl
              ? 'Change picture'
              : 'Add a picture'}
        </label>
        <p className="registration__hint" id={id + '-hint'}>
          JPEG or PNG, up to 5 MB.
        </p>
        <div role="status">
          {state.uploading ? (
            <span className="rs-visually-hidden">Saving your picture.</span>
          ) : (
            state.notice && <p className="rs-status">{state.notice}</p>
          )}
        </div>
        {state.problem && (
          <p className="rs-status rs-status--error" role="alert">
            {state.problem}
          </p>
        )}
      </div>
    </div>
  );
}
