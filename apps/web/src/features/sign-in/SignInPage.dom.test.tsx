// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, expect, test, vi } from 'vitest';
import type {
  RegistrationApi,
  ResendOutcome,
} from '../registration/registrationApi';
import type { SignInApi, SignInOutcome } from './signInApi';
import { activationRequested } from '../registration/resendWait';
import { createSignInApi } from './signInApi';
import { createSignInFlow } from './signInFlow';
import { SignInView } from './SignInPage';

(
  globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }
).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement | undefined;
afterEach(() => {
  host?.remove();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

function mount(
  outcome: SignInOutcome,
  resendApi?: Pick<RegistrationApi, 'resendActivation'>,
) {
  return mountApi({ signIn: vi.fn(async () => outcome) }, resendApi);
}

function mountApi(
  api: SignInApi,
  resendApi?: Pick<RegistrationApi, 'resendActivation'>,
) {
  const session = { signIn: vi.fn(), getGeneration: () => 0 };
  const flow = createSignInFlow(api, session);
  host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);
  act(() => root.render(<SignInView flow={flow} resendApi={resendApi} />));
  const form = host.querySelector('form')!;
  const field = (name: string) =>
    form.elements.namedItem(name) as HTMLInputElement;
  const submit = () =>
    act(async () => {
      form.requestSubmit();
    });
  return { api, session, form, field, submit };
}

test('CP-LOGIN-S01: signs in with a phone number after switching the method', async () => {
  const page = mount({
    kind: 'signed-in',
    session: {
      accessToken: '<SYNTHETIC_JWE>',
      expiresInSeconds: 900,
      customerId: 'c-1',
      role: 'CUSTOMER',
    },
  });
  act(() => {
    page.form.querySelector<HTMLInputElement>('input[value="phone"]')!.click();
  });
  expect(page.field('email')).toBeNull();
  // The country list, with the flag of the chosen country beside it.
  const code = page.form.querySelector<HTMLSelectElement>(
    'select[name="phone.dialCode"]',
  )!;
  act(() => {
    code.value = '+84';
    code.dispatchEvent(new Event('change', { bubbles: true }));
  });
  expect(page.form.querySelector('.dial-code > img')?.getAttribute('src')).toBe(
    '/flags/vn.svg',
  );
  page.field('phone.number').value = '900 000 001';
  page.field('password').value = 'Synthetic1!';
  await page.submit();
  expect(page.api.signIn).toHaveBeenCalledWith(
    {
      phone: { dialCode: '+84', number: '900000001' },
      password: 'Synthetic1!',
    },
    expect.any(AbortSignal),
  );
  expect(page.session.signIn).toHaveBeenCalledTimes(1);
  expect(host!.querySelector('h1')?.textContent).toBe('Signed in');
});

test('CP-LOGIN-S01: focuses the first field to fix before calling Identity', async () => {
  const page = mount({ kind: 'rejected' });
  await page.submit();
  expect(page.api.signIn).not.toHaveBeenCalled();
  expect(document.activeElement).toBe(page.field('email'));
});

test('switching sign-in methods animates the field height without replacing the password', () => {
  const page = mount({ kind: 'rejected' });
  const fields = page.form.querySelector<HTMLElement>('.auth__method-fields')!;
  const password = page.field('password');
  password.value = 'Synthetic1!';
  const cancel = vi.fn();
  const animate = vi.fn<(frames: Keyframe[]) => { cancel: typeof cancel }>(
    () => ({ cancel }),
  );
  const descriptor = Object.getOwnPropertyDescriptor(
    Element.prototype,
    'animate',
  );
  Object.defineProperty(Element.prototype, 'animate', {
    configurable: true,
    value: animate,
  });
  vi.stubGlobal(
    'matchMedia',
    vi.fn(() => ({ matches: true })),
  );
  vi.spyOn(fields, 'getBoundingClientRect').mockImplementation(
    () => ({ height: page.field('email') ? 52 : 145 }) as DOMRect,
  );
  const switchTo = (method: string) =>
    act(() =>
      page.form
        .querySelector<HTMLInputElement>(`input[value="${method}"]`)!
        .click(),
    );
  const heights = () => animate.mock.calls.at(-1)?.[0];
  try {
    switchTo('phone');
    expect(heights()).toEqual([
      { blockSize: '52px', overflow: 'clip' },
      { blockSize: '145px', overflow: 'clip' },
    ]);
    switchTo('email');
    expect(cancel).toHaveBeenCalled();
    expect(heights()).toEqual([
      { blockSize: '145px', overflow: 'clip' },
      { blockSize: '52px', overflow: 'clip' },
    ]);
    expect(page.field('password')).toBe(password);
    expect(password.value).toBe('Synthetic1!');
  } finally {
    if (descriptor)
      Object.defineProperty(Element.prototype, 'animate', descriptor);
    else Reflect.deleteProperty(Element.prototype, 'animate');
    vi.unstubAllGlobals();
  }
});

test('sign-in has persistent floating labels and does not send credentials offline', async () => {
  const onLine = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
  try {
    const page = mount({ kind: 'rejected' });
    const email = page.field('email');
    email.value = 'guest@example.test';
    page.field('password').value = 'Synthetic1!';
    expect(email.labels?.[0]?.textContent).toBe('Email');
    expect(email.parentElement?.matches('.rs-float')).toBe(true);
    expect(
      email.parentElement
        ?.querySelector('.rs-tick')
        ?.getAttribute('aria-hidden'),
    ).toBe('true');
    await page.submit();
    expect(page.api.signIn).not.toHaveBeenCalled();
    expect(host!.querySelector('.rs-state--offline')?.textContent).toContain(
      'Reconnect to sign in',
    );
    expect(email.value).toBe('guest@example.test');
  } finally {
    onLine.mockRestore();
  }
});

test('CP-LOGIN-M02: keeps the typed identifier after a rejected attempt', async () => {
  const page = mount({ kind: 'rejected' });
  page.field('email').value = 'synthetic_user@example.com';
  page.field('password').value = 'Wrong1!';
  await page.submit();
  expect(page.field('email').value).toBe('synthetic_user@example.com');
  expect(host!.querySelector('[role="alert"]')?.textContent).toBe(
    'The email, phone number or password is incorrect.',
  );
});

let accounts = 0;

async function inactive(
  resendActivation: RegistrationApi['resendActivation'],
  method: 'email' | 'phone' = 'email',
) {
  // The wait between two emails belongs to an address, so every test uses its own.
  const email = `synthetic_${++accounts}@example.com`;
  const page = mount({ kind: 'not-activated' }, { resendActivation });
  if (method === 'phone') {
    act(() => {
      page.form
        .querySelector<HTMLInputElement>('input[value="phone"]')!
        .click();
    });
    page.field('phone.dialCode').value = '+84';
    page.field('phone.number').value = '900000001';
  } else {
    page.field('email').value = ` ${email} `;
  }
  page.field('password').value = 'Synthetic1!';
  await page.submit();
  return { ...page, email };
}

/** Changes a field the way a customer does, so React notices it. */
function type(input: HTMLInputElement, value: string) {
  act(() => {
    Object.getOwnPropertyDescriptor(
      HTMLInputElement.prototype,
      'value',
    )!.set!.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

const choose = (page: ReturnType<typeof mount>, method: 'email' | 'phone') =>
  act(() =>
    page.form
      .querySelector<HTMLInputElement>(`input[value="${method}"]`)!
      .click(),
  );

const resendButton = () =>
  [...host!.querySelectorAll('button')].find((button) =>
    /resend|sending/i.test(button.textContent),
  )!;

test('CP-REG-S03: resends the activation email to the address that was just refused', async () => {
  let answer: (outcome: ResendOutcome) => void = () => undefined;
  const resendActivation = vi.fn(
    () => new Promise<ResendOutcome>((resolve) => (answer = resolve)),
  );
  const page = await inactive(resendActivation);
  expect(resendButton().textContent).toBe('Resend email');
  expect(resendActivation).not.toHaveBeenCalled();

  resendButton().focus();
  act(() => resendButton().click());
  act(() => resendButton().click());
  expect(resendActivation).toHaveBeenCalledTimes(1);
  expect(resendActivation).toHaveBeenCalledWith(page.email);
  expect(resendButton().getAttribute('aria-disabled')).toBe('true');
  expect(document.activeElement).toBe(resendButton());

  await act(async () => answer({ kind: 'accepted' }));
  // 202 does not confirm that the account exists or that an email was sent.
  expect(host!.textContent).toContain(
    `If ${page.email} has an account that needs activation, we’ll send a new link.`,
  );
  expect(resendButton().textContent).toBe('Resend email in 20s');
  expect(resendButton().getAttribute('aria-disabled')).toBe('true');
  // Asking for an email is not another sign-in attempt.
  expect(page.api.signIn).toHaveBeenCalledTimes(1);
  expect(page.field('password').value).toBe('Synthetic1!');
});

test.each<[ResendOutcome, string]>([
  [
    { kind: 'limited', retryAfter: 30 },
    'Too many attempts. Try again in 30 seconds.',
  ],
  [
    { kind: 'unavailable' },
    'We cannot send a new link right now. Try again shortly.',
  ],
  [
    { kind: 'unknown' },
    'We could not confirm your request. Check your connection and try again.',
  ],
])(
  'CP-REG-S03: explains %j and lets the customer retry',
  async (outcome, message) => {
    const resendActivation = vi.fn(async () => outcome);
    await inactive(resendActivation);
    await act(async () => resendButton().click());
    const alerts = [...host!.querySelectorAll('[role=alert]')];
    expect(alerts.map((alert) => alert.textContent)).toContain(message);
    await act(async () => resendButton().click());
    expect(resendActivation).toHaveBeenCalledTimes(2);
  },
);

test('CP-REG-S03: asks for the email after a phone sign-in', async () => {
  const resendActivation = vi.fn(async () => ({ kind: 'accepted' as const }));
  const page = await inactive(resendActivation, 'phone');
  const form = host!.querySelectorAll('form')[1]!;
  type(form.elements.namedItem('email') as HTMLInputElement, page.email);
  await act(async () => form.requestSubmit());
  expect(resendActivation).toHaveBeenCalledWith(page.email);
  // This form, also used by the activation page, waits like the button does.
  expect(form.querySelector('button')!.textContent).toBe(
    'Send new link in 20s',
  );
  await act(async () => form.requestSubmit());
  expect(resendActivation).toHaveBeenCalledOnce();
});

test('another email or method takes the resend button away until the next sign-in', async () => {
  const resendActivation = vi.fn(async () => ({ kind: 'accepted' as const }));
  const page = await inactive(resendActivation);
  expect(resendButton()).toBeDefined();
  type(page.field('password'), 'Another1!');
  expect(resendButton()).toBeDefined();

  const other = `other_${page.email}`;
  type(page.field('email'), other);
  expect(resendButton()).toBeUndefined();
  await page.submit();
  await act(async () => resendButton().click());
  expect(resendActivation).toHaveBeenCalledExactlyOnceWith(other);

  choose(page, 'phone');
  expect(resendButton()).toBeUndefined();
  choose(page, 'email');
  expect(resendButton()).toBeUndefined();
});

test('after a phone sign-in, another number or method takes the email form away', async () => {
  const page = await inactive(vi.fn(), 'phone');
  const forms = () => host!.querySelectorAll('form').length;
  expect(forms()).toBe(2);
  type(page.field('phone.number'), '900000002');
  expect(forms()).toBe(1);
  await page.submit();
  expect(forms()).toBe(2);
  choose(page, 'email');
  expect(forms()).toBe(1);
});

test.each(['email', 'method'])(
  'an answer that arrives after the %s changed offers no resend',
  async (change) => {
    let answer: (outcome: SignInOutcome) => void = () => undefined;
    const page = mountApi(
      { signIn: () => new Promise((resolve) => (answer = resolve)) },
      { resendActivation: vi.fn() },
    );
    type(page.field('email'), 'first@example.com');
    type(page.field('password'), 'Synthetic1!');
    await page.submit();
    if (change === 'email') type(page.field('email'), 'second@example.com');
    else choose(page, 'phone');
    await act(async () => answer({ kind: 'not-activated' }));
    expect(host!.querySelector('[role=alert]')?.textContent).toMatch(
      /^Activate your account first/,
    );
    expect(resendButton()).toBeUndefined();
    expect(host!.querySelectorAll('form')).toHaveLength(1);
  },
);

test.each([
  ['Identity', '{"code":"ACCOUNT_NOT_ACTIVATED"}', true],
  ['a proxy, with a page', '<h1>Forbidden</h1>', false],
  ['a proxy, without a body', null, false],
  ['another rule', '{"code":"ORIGIN_NOT_ALLOWED"}', false],
])('a 403 from %s offers a resend: %s, %s', async (_, body, offered) => {
  const page = mountApi(
    createSignInApi(async () => new Response(body, { status: 403 })),
    { resendActivation: vi.fn() },
  );
  page.field('email').value = 'forbidden@example.com';
  page.field('password').value = 'Synthetic1!';
  await page.submit();
  expect(Boolean(resendButton())).toBe(offered);
  expect(host!.querySelector('[role=alert]')?.textContent).toMatch(
    offered ? /^Activate your account/ : /^Sign-in is temporarily unavailable/,
  );
});

test('the wait from the sign-up page continues on the sign-in page', async () => {
  vi.useFakeTimers();
  activationRequested(`synthetic_${accounts + 1}@example.com`);
  await vi.advanceTimersByTimeAsync(5000);
  await inactive(vi.fn());
  expect(resendButton().textContent).toBe('Resend email in 15s');
});

test('a click checks the wait again when the label is out of date', async () => {
  const now = vi.spyOn(performance, 'now').mockReturnValue(100_000);
  const resendActivation = vi.fn(async () => ({ kind: 'accepted' as const }));
  const page = await inactive(resendActivation);
  expect(resendButton().textContent).toBe('Resend email');
  // Another part of the page asked for this address after the last render.
  activationRequested(page.email);
  await act(async () => resendButton().click());
  expect(resendActivation).not.toHaveBeenCalled();
  expect(resendButton().textContent).toBe('Resend email in 20s');
  // A background tab can skip the countdown.
  now.mockReturnValue(120_000);
  await act(async () => resendButton().click());
  expect(resendActivation).toHaveBeenCalledExactlyOnceWith(page.email);
});

test('only an account that waits for activation gets the resend button', async () => {
  const page = mount({ kind: 'rejected' });
  page.field('email').value = 'synthetic_user@example.com';
  page.field('password').value = 'Synthetic1!';
  await page.submit();
  expect(host!.querySelector('[role=alert]')).not.toBeNull();
  expect(resendButton()).toBeUndefined();
});
