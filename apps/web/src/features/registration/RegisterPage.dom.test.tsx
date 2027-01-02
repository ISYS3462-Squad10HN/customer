// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { RegistrationView } from './RegisterPage';
import type { RegistrationOutcome, ResendOutcome } from './registrationApi';
import { createRegistrationFlow } from './registrationFlow';
import { activationRequested, secondsUntilResend } from './resendWait';

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

async function open(...outcomes: RegistrationOutcome[]) {
  const register = vi.fn(async () => outcomes.shift()!);
  const resendActivation = vi.fn(async (): Promise<ResendOutcome> => ({
    kind: 'accepted',
  }));
  const flow = createRegistrationFlow({ register });
  await act(async () =>
    root.render(
      <RegistrationView
        flow={flow}
        resendApi={{ resendActivation }}
        sso={<a href="/google">Sign up with Google</a>}
      />,
    ),
  );
  return { register, resendActivation };
}

const field = (name: string) =>
  host.querySelector('form')!.elements.namedItem(name) as HTMLInputElement;
const button = (text: string | RegExp) =>
  [...host.querySelectorAll('button')].find((item) =>
    typeof text === 'string'
      ? item.textContent === text
      : text.test(item.textContent),
  )!;
const shown = () =>
  [...host.querySelectorAll('fieldset')]
    .filter((step) => !step.hidden)
    .map((step) => step.querySelector('legend')!.textContent);

function fill(values: Record<string, string>) {
  for (const [name, value] of Object.entries(values)) field(name).value = value;
}
const press = (text: string) => act(async () => button(text).click());

const account = (email: string) => ({
  email,
  password: 'Synthetic1!',
  repeatPassword: 'Synthetic1!',
});
const contact = {
  'phone.dialCode': '+84',
  'phone.number': '900 000 001',
  countryOfResidence: 'VN',
};

async function complete(email: string) {
  fill(account(email));
  await press('Continue');
  fill(contact);
  await press('Continue');
  fill({ birthday: '1999-04-02' });
  await press('Create account');
}

test('CP-REG-S01: asks for one step at a time and sends everything once', async () => {
  const { register } = await open({ kind: 'created', emailSent: true });
  expect(shown()).toEqual(['Step 1 of 3 Email and password']);
  expect(button('Back')).toBeUndefined();
  expect(host.textContent).toContain('Sign up with Google');

  // Only the problems of this step are shown, and focus moves to the first one.
  fill({ email: 'steps@example.com', password: 'weak' });
  await press('Continue');
  expect(shown()).toEqual(['Step 1 of 3 Email and password']);
  expect(document.activeElement).toBe(field('password'));
  expect(
    [...host.querySelectorAll('[aria-invalid]')].map((item) =>
      item.getAttribute('name'),
    ),
  ).toEqual(['password', 'repeatPassword']);

  fill(account('steps@example.com'));
  await press('Continue');
  expect(shown()).toEqual(['Step 2 of 3 Phone and country']);
  expect(document.activeElement).toBe(field('phone.dialCode'));
  expect(host.textContent).not.toContain('Sign up with Google');

  // Back keeps the entries of both steps.
  fill(contact);
  await press('Back');
  expect(field('email').value).toBe('steps@example.com');
  expect(document.activeElement).toBe(field('email'));
  await press('Continue');
  expect(field('phone.number').value).toBe('900 000 001');
  await press('Continue');
  expect(shown()).toEqual(['Step 3 of 3 About you']);
  expect(register).not.toHaveBeenCalled();

  fill({ birthday: '1999-04-02' });
  await press('Create account');
  expect(register).toHaveBeenCalledExactlyOnceWith({
    ...account('steps@example.com'),
    phone: { dialCode: '+84', number: '900000001' },
    countryOfResidence: 'VN',
    birthday: '1999-04-02',
    passportNumber: null,
  });
  expect(host.querySelector('h1')?.textContent).toBe('Check your email');
});

test('CP-REG-S02: returns to the step of a refused field and keeps the other answers', async () => {
  const { register } = await open(
    { kind: 'email-taken' },
    { kind: 'phone-taken' },
    { kind: 'unavailable' },
  );
  await complete('taken@example.com');
  expect(shown()).toEqual(['Step 1 of 3 Email and password']);
  expect(document.activeElement).toBe(field('email'));
  expect(host.textContent).toContain('This email is already registered');

  fill({ email: 'free@example.com' });
  await press('Continue');
  await press('Continue');
  await press('Create account');
  expect(shown()).toEqual(['Step 2 of 3 Phone and country']);
  expect(document.activeElement).toBe(field('phone.number'));

  fill({ 'phone.number': '900000002' });
  await press('Continue');
  await press('Create account');
  // No field is wrong here, so the customer stays on the last step and can try again.
  expect(shown()).toEqual(['Step 3 of 3 About you']);
  expect(host.querySelector('[role=alert]')?.textContent).toMatch(
    /^Registration is temporarily unavailable/,
  );
  expect(register).toHaveBeenLastCalledWith(
    expect.objectContaining({
      email: 'free@example.com',
      phone: { dialCode: '+84', number: '900000002' },
      birthday: '1999-04-02',
    }),
  );
});

test('a server answer about two steps shows the second problem when its step is reached', async () => {
  await open({
    kind: 'invalid',
    errors: { email: 'Bad email', birthday: 'Bad date' },
  });
  await complete('two@example.com');
  expect(shown()).toEqual(['Step 1 of 3 Email and password']);
  // Continuing with the same email is a new attempt, and Back still shows why it was refused.
  await press('Continue');
  expect(shown()).toEqual(['Step 2 of 3 Phone and country']);
  await press('Back');
  expect(field('email').getAttribute('aria-invalid')).toBe('true');
  expect(host.textContent).toContain('Bad email');

  fill({ email: 'corrected@example.com' });
  await press('Continue');
  expect(field('email').getAttribute('aria-invalid')).toBeNull();
  expect(host.textContent).not.toContain('Bad email');
  await press('Continue');
  expect(shown()).toEqual(['Step 3 of 3 About you']);
  expect(host.textContent).toContain('Bad date');
});

test.each([true, false])(
  'CP-REG-S03: another email can be asked for 20 seconds after the last one (sent: %s)',
  async (emailSent) => {
    vi.useFakeTimers();
    const { resendActivation } = await open({ kind: 'created', emailSent });
    const email = `wait_${emailSent}@example.com`;
    await complete(email);
    const resend = () => button(/^Resend email/);
    const wait = (seconds: number) =>
      act(async () => vi.advanceTimersByTimeAsync(seconds * 1000));

    expect(resend().textContent).toBe('Resend email in 20s');
    expect(resend().getAttribute('aria-disabled')).toBe('true');
    await wait(19);
    expect(resend().textContent).toBe('Resend email in 1s');
    await act(async () => resend().click());
    expect(resendActivation).not.toHaveBeenCalled();

    await wait(1);
    expect(resend().textContent).toBe('Resend email');
    expect(resend().getAttribute('aria-disabled')).toBe('false');
    await act(async () => resend().click());
    expect(resendActivation).toHaveBeenCalledExactlyOnceWith(email);
    expect(host.textContent).toContain(
      `If ${email} has an account that needs activation, we’ll send a new link.`,
    );
    expect(resend().textContent).toBe('Resend email in 20s');
  },
);

test('the wait belongs to one address and ignores changes of the clock', () => {
  vi.useFakeTimers();
  activationRequested('Clock@example.com');
  expect(secondsUntilResend('clock@example.com ')).toBe(20);
  expect(secondsUntilResend('other@example.com')).toBe(0);
  vi.setSystemTime(Date.now() - 3_600_000);
  vi.advanceTimersByTime(19_001);
  expect(secondsUntilResend('clock@example.com')).toBe(1);
  vi.setSystemTime(Date.now() + 3_600_000);
  expect(secondsUntilResend('clock@example.com')).toBe(1);
  vi.advanceTimersByTime(999);
  expect(secondsUntilResend('clock@example.com')).toBe(0);
});
