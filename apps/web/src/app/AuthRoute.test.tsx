// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { CustomerPortal } from './CustomerPortal';
import { navigate } from './navigation';

const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
let frames: FrameRequestCallback[] = [];
let clock = 0;

function motion(reduce: boolean) {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: reduce && query.includes('reduce'),
    media: query,
    addEventListener() {},
    removeEventListener() {},
  }));
}

/** Runs queued animation frames until `ms` of animation time has passed. */
async function advance(ms: number) {
  const end = clock + ms;
  await act(async () => {
    while (clock < end) {
      clock += 16;
      const queued = frames;
      frames = [];
      queued.forEach((frame) => frame(clock));
    }
  });
}

const card = () => host.querySelector<HTMLElement>('.auth-layout__card');
const heading = () => host.querySelector('main h1')?.textContent;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('requestAnimationFrame', (frame: FrameRequestCallback) => {
    frames.push(frame);
    return frames.length;
  });
  vi.stubGlobal('cancelAnimationFrame', () => {
    frames = [];
  });
  frames = [];
  clock = 0;
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  history.replaceState(null, '', '/');
  vi.unstubAllGlobals();
});

test('both addresses open directly with their own form on the matching side', async () => {
  motion(false);
  history.replaceState(null, '', '/register');
  await act(async () => root.render(<CustomerPortal />));
  expect(heading()).toBe('Create account');
  expect(card()?.dataset.side).toBe('register');
  expect(host.querySelector('.auth-art__caption')?.textContent).toBe(
    'Stays in Japan & South Korea',
  );
  // The scene is decorative; the form keeps the page's only heading.
  expect(host.querySelectorAll('main h1')).toHaveLength(1);
  expect(
    host.querySelector('.auth-layout__liquid')?.getAttribute('aria-hidden'),
  ).toBe('true');
});

test('switching pages pours the panel across the same card and swaps forms while it is covered', async () => {
  motion(false);
  history.replaceState(null, '', '/sign-in');
  await act(async () => root.render(<CustomerPortal />));
  const before = card();
  await act(async () => navigate('/register'));
  // The old form stays a moment but cannot be used.
  await advance(200);
  expect(heading()).toBe('Sign in');
  expect(host.querySelector('.auth-layout__form')?.hasAttribute('inert')).toBe(
    true,
  );
  await advance(700);
  expect(card()).toBe(before);
  expect(heading()).toBe('Create account');
  expect(card()?.dataset.side).toBe('register');
  expect(host.querySelector('.auth-layout__form')?.hasAttribute('inert')).toBe(
    false,
  );
  expect(card()?.style.getPropertyValue('--auth-form-opacity')).toBe('1');
});

test('going back before the panel covers the card turns it around without showing the other form', async () => {
  motion(false);
  history.replaceState(null, '', '/sign-in');
  await act(async () => root.render(<CustomerPortal />));
  await act(async () => navigate('/register'));
  await advance(150);
  await act(async () => navigate('/sign-in'));
  const seen = new Set<string | null | undefined>();
  for (let i = 0; i < 40; i++) {
    await advance(25);
    seen.add(heading());
  }
  expect([...seen]).toEqual(['Sign in']);
  expect(card()?.dataset.side).toBe('signIn');
});

test('reduced motion switches at once and keeps every form control', async () => {
  motion(true);
  history.replaceState(null, '', '/sign-in');
  await act(async () => root.render(<CustomerPortal />));
  await act(async () => navigate('/register'));
  expect(heading()).toBe('Create account');
  expect(frames).toHaveLength(0);
  const names = [...host.querySelectorAll('main form [name]')].map((field) =>
    field.getAttribute('name'),
  );
  expect(names).toEqual([
    'email',
    'phone.dialCode',
    'phone.number',
    'countryOfResidence',
    'birthday',
    'passportNumber',
    'password',
    'repeatPassword',
  ]);
});
