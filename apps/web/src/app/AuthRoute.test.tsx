// @vitest-environment jsdom
import { readFileSync } from 'node:fs';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { liquidFrame } from '../shared/headless/liquidPanel';
import { CustomerPortal } from './CustomerPortal';
import { navigate } from './navigation';

// Read from disk (tests run from apps/web): the runner does not serve CSS source to imports.
const layoutCss = readFileSync('src/shared/ui/auth-layout.css', 'utf8');
const formCss = readFileSync(
  'src/features/registration/registration.css',
  'utf8',
);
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
const panelPath = () =>
  host.querySelector('.auth-layout__panel')?.getAttribute('d');
const formInert = () =>
  host.querySelector('.auth-layout__form')?.hasAttribute('inert');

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
  vi.unstubAllEnvs();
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
  await advance(500);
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

test('the panel starts from where it is, never from its destination', async () => {
  motion(false);
  history.replaceState(null, '', '/sign-in');
  await act(async () => root.render(<CustomerPortal />));
  await act(async () => navigate('/register'));
  // Before the first frame the panel still has its sign-in shape.
  expect(panelPath()).toBe(liquidFrame(0).panel);
  await advance(16);
  expect(panelPath()).not.toBe(liquidFrame(1).panel);
});

test('the new form stays unusable until it is fully visible, in both directions', async () => {
  motion(false);
  history.replaceState(null, '', '/sign-in');
  await act(async () => root.render(<CustomerPortal />));
  for (const [path, title] of [
    ['/register', 'Create account'],
    ['/sign-in', 'Sign in'],
  ] as const) {
    await act(async () => navigate(path));
    await advance(400);
    // Past the midpoint the new form is in place but still fading in.
    expect(heading()).toBe(title);
    expect(
      Number(card()?.style.getPropertyValue('--auth-form-opacity')),
    ).toBeLessThan(1);
    expect(formInert()).toBe(true);
    await advance(300);
    expect(card()?.style.getPropertyValue('--auth-form-opacity')).toBe('1');
    expect(formInert()).toBe(false);
  }
});

test('the scene settles: no decorative loop runs past five seconds', () => {
  expect(layoutCss).not.toMatch(/infinite/);
  const loops = [
    ...layoutCss.matchAll(/animation: auth-[\w-]+ ([\d.]+)s [\w-]+ (\d+)/g),
  ];
  expect(loops).toHaveLength(5);
  for (const [, seconds, count] of loops) {
    expect(Number(seconds) * Number(count)).toBeLessThanOrEqual(5);
  }
});

test.each([
  ['/sign-in', 3],
  ['/register', 1],
])('every link under the form on %s has a 44px target', async (path, count) => {
  motion(true);
  vi.stubEnv('VITE_PASSWORD_RESET', 'true');
  const style = document.createElement('style');
  style.textContent = formCss;
  document.head.append(style);
  history.replaceState(null, '', path);
  await act(async () => root.render(<CustomerPortal />));
  const links = [...host.querySelectorAll('main .auth a')];
  expect(links).toHaveLength(count);
  for (const link of links) {
    const { display, minHeight, minWidth } = getComputedStyle(link);
    // Inline boxes ignore a minimum size.
    expect(display).not.toBe('inline');
    expect(parseFloat(minHeight)).toBeGreaterThanOrEqual(44);
    expect(parseFloat(minWidth)).toBeGreaterThanOrEqual(44);
  }
  style.remove();
});

test('reduced motion switches at once and keeps every form control', async () => {
  motion(true);
  history.replaceState(null, '', '/sign-in');
  await act(async () => root.render(<CustomerPortal />));
  await act(async () => navigate('/register'));
  expect(heading()).toBe('Create account');
  expect(frames).toHaveLength(0);
  expect(formInert()).toBe(false);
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
