// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, expect, test, vi } from 'vitest';
import type { SignInApi, SignInOutcome } from './signInApi';
import { createSignInFlow } from './signInFlow';
import { SignInView } from './SignInPage';

(
  globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }
).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement | undefined;
afterEach(() => host?.remove());

function mount(outcome: SignInOutcome) {
  const api: SignInApi = { signIn: vi.fn(async () => outcome) };
  const session = { signIn: vi.fn(), getGeneration: () => 0 };
  const flow = createSignInFlow(api, session);
  host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);
  act(() => root.render(<SignInView flow={flow} />));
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
