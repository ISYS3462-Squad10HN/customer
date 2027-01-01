import { expect, test, vi } from 'vitest';
import type { ProfileDetails } from '../registration/registrationRules';
import type { Profile, ProfileApi, SaveOutcome } from './profileApi';
import { changes, createProfileFlow } from './profileFlow';

const profile: Profile = {
  email: 'synthetic@example.test',
  phone: { dialCode: '+84', number: '912345678' },
  countryOfResidence: 'VN',
  birthday: '1999-04-02',
  passportNumber: 'B1234567',
  authMethod: 'LOCAL',
  avatarUrl: null,
};
const {
  email: _email,
  authMethod: _method,
  avatarUrl: _avatar,
  ...details
} = profile;
const other = { dialCode: '+84', number: '987654321' };

async function opened(...outcomes: (SaveOutcome | Promise<SaveOutcome>)[]) {
  const read = vi.fn<ProfileApi['read']>(async () => ({
    kind: 'profile',
    profile,
  }));
  const save = vi.fn<ProfileApi['save']>(
    async () => outcomes.shift() ?? { kind: 'unknown' },
  );
  const flow = createProfileFlow({ read, save });
  const leave = flow.open();
  await vi.waitFor(() => expect(flow.getState().status).toBe('ready'));
  const ready = () => {
    const state = flow.getState();
    if (state.status !== 'ready') throw new Error(state.status);
    return state;
  };
  return { flow, read, save, ready, leave };
}

function later() {
  let give!: (outcome: SaveOutcome) => void;
  const answer = new Promise<SaveOutcome>((resolve) => {
    give = resolve;
  });
  return { answer, give };
}

test('sends only the fields that differ from what the page showed', () => {
  expect(changes(profile, details)).toEqual({});
  expect(changes(profile, { ...details, phone: other })).toEqual({
    phone: other,
  });
  expect(
    changes(profile, {
      ...details,
      phone: { ...details.phone, dialCode: '+1' },
    }),
  ).toEqual({ phone: { dialCode: '+1', number: '912345678' } });
  // An emptied passport number is removed, which a merge patch says with null.
  expect(
    changes(profile, {
      ...details,
      birthday: '2000-01-01',
      passportNumber: null,
    }),
  ).toEqual({ birthday: '2000-01-01', passportNumber: null });
});

test('a save without changes sends nothing and says so', async () => {
  const { flow, save, ready } = await opened();
  await flow.save(details);
  expect(save).not.toHaveBeenCalled();
  expect(ready().notice).toBe('There are no changes to save.');
});

test('a wrong value is reported at its field before anything is sent', async () => {
  const { flow, save, ready } = await opened();
  await flow.save({ ...details, phone: { dialCode: '+84', number: 'abc' } });
  expect(save).not.toHaveBeenCalled();
  expect(Object.keys(ready().errors)).toEqual(['phone.number']);
});

test('a saved value that today’s rules refuse does not block another edit', async () => {
  // For example, a passport number stored before the limit of 64 characters.
  const passportNumber = 'X'.repeat(65);
  const old = { ...profile, passportNumber };
  const read = async () => ({ kind: 'profile', profile: old }) as const;
  const save = vi.fn<ProfileApi['save']>(async () => ({ kind: 'unknown' }));
  const flow = createProfileFlow({ read, save });
  flow.open();
  await vi.waitFor(() => expect(flow.getState().status).toBe('ready'));
  await flow.save({ ...details, passportNumber, phone: other });
  expect(save).toHaveBeenCalledExactlyOnceWith({ phone: other });
});

test('CP-PROFILE-U01: shows a value that another device saved meanwhile', async () => {
  const stored = { ...profile, phone: other, birthday: '1999-04-03' };
  const { flow, ready } = await opened({ kind: 'profile', profile: stored });
  await flow.save({ ...details, phone: other });
  expect(ready()).toMatchObject({
    profile: stored,
    revision: 1,
    notice: 'Your changes are saved.',
    problem: undefined,
    errors: {},
  });
  // The next edit is compared with the saved values.
  flow.edited();
  expect(ready().notice).toBeUndefined();
  await flow.save({ ...details, phone: other, birthday: '1999-04-03' });
  expect(ready().notice).toBe('There are no changes to save.');
});

test('a form that already shows the saved values is not filled again', async () => {
  const stored = { ...profile, phone: other };
  const { flow, ready } = await opened({ kind: 'profile', profile: stored });
  await flow.save({ ...details, phone: other });
  expect(ready()).toMatchObject({ profile: stored, revision: 0 });
  expect(ready().notice).toBe('Your changes are saved.');
});

test('a second submit waits for the first one', async () => {
  const { answer, give } = later();
  const { flow, save, ready } = await opened(answer);
  const edit = { ...details, phone: other };
  const first = flow.save(edit);
  expect(ready().saving).toBe(true);
  await flow.save(edit);
  expect(save).toHaveBeenCalledOnce();
  give({ kind: 'profile', profile: { ...profile, phone: other } });
  await first;
  expect(ready().saving).toBeUndefined();
});

test('typing during a save stays in the form', async () => {
  const { answer, give } = later();
  const { flow, save, ready } = await opened(answer);
  const saving = flow.save({ ...details, phone: other });
  flow.edited();
  // Another device changed the birthday, which this form still shows as it was.
  const stored = { ...profile, phone: other, birthday: '1999-04-03' };
  give({ kind: 'profile', profile: stored });
  await saving;
  expect(ready().revision).toBe(0);
  expect(ready().notice).toContain('except what you changed since');
  // The next save sends the newer typing only. It does not put the old birthday back.
  await flow.save({ ...details, phone: other, passportNumber: 'C7654321' });
  expect(save).toHaveBeenLastCalledWith({ passportNumber: 'C7654321' });
});

test.each<[SaveOutcome, object]>([
  [
    { kind: 'invalid', errors: { countryOfResidence: 'Not yet' } },
    { errors: { countryOfResidence: 'Not yet' }, problem: undefined },
  ],
  [
    { kind: 'invalid', errors: {} },
    { problem: expect.stringContaining('not accepted') },
  ],
  [
    { kind: 'phone-taken' },
    {
      errors: { 'phone.number': expect.stringContaining('already registered') },
    },
  ],
  [
    { kind: 'limited', retryAfter: 30 },
    { problem: 'Too many attempts. Try again in 30 seconds.' },
  ],
])('after %o the form stays as typed', async (outcome, expected) => {
  const { flow, ready } = await opened(outcome);
  await flow.save({ ...details, phone: other });
  expect(ready()).toMatchObject({
    ...expected,
    profile,
    revision: 0,
    unsure: [],
    notice: undefined,
  });
});

test('after an answer that never came, taking the edit back is sent as well', async () => {
  const { flow, save, ready } = await opened(
    { kind: 'unknown' },
    { kind: 'limited' },
    { kind: 'profile', profile },
  );
  await flow.save({ ...details, phone: other });
  expect(ready().problem).toContain('could not confirm');
  // The number may have been saved, so the old one is no longer "unchanged".
  const back: ProfileDetails = details;
  await flow.save(back);
  await flow.save(back);
  expect(save.mock.calls.slice(1)).toEqual([
    [{ phone: details.phone }],
    [{ phone: details.phone }],
  ]);
  // Once an answer arrives, only real changes are sent again.
  await flow.save(back);
  expect(save).toHaveBeenCalledTimes(3);
});

test('an answer that arrives after leaving changes nothing', async () => {
  const { answer, give } = later();
  const { flow, ready, leave } = await opened(answer);
  const saving = flow.save({ ...details, phone: other });
  leave();
  give({ kind: 'phone-taken' });
  await saving;
  expect(ready().errors).toEqual({});
});

test('reading again after a failure', async () => {
  const read = vi
    .fn<ProfileApi['read']>()
    .mockResolvedValueOnce({ kind: 'unavailable' })
    .mockResolvedValue({ kind: 'profile', profile });
  const flow = createProfileFlow({ read, save: vi.fn() });
  flow.open();
  await vi.waitFor(() => expect(flow.getState().status).toBe('unavailable'));
  // Nothing is on the page to save or to edit yet.
  await flow.save(details);
  flow.edited();
  const reading = flow.reload();
  expect(flow.getState().status).toBe('loading');
  await reading;
  expect(flow.getState().status).toBe('ready');
});

test('only the latest visit shows its answer', async () => {
  const replies: ((outcome: { kind: 'disabled' | 'unavailable' }) => void)[] =
    [];
  const read = vi.fn<ProfileApi['read']>(
    () => new Promise((resolve) => replies.push(resolve)),
  );
  const flow = createProfileFlow({ read, save: vi.fn() });
  // React opens the page twice in development.
  flow.open()();
  flow.open();
  replies[0]!({ kind: 'unavailable' });
  await Promise.resolve();
  expect(flow.getState().status).toBe('loading');
  replies[1]!({ kind: 'disabled' });
  await vi.waitFor(() => expect(flow.getState().status).toBe('disabled'));
  expect(read.mock.calls.map(([signal]) => signal.aborted)).toEqual([
    true,
    false,
  ]);
});
