import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, expect, test, vi } from 'vitest';
import { PremiumMembership } from './PremiumMembership';
import type { Membership } from './membership';

const clock = vi.hoisted(() => ({
  effect: undefined as (() => void | (() => void)) | undefined,
  update: vi.fn(),
}));

vi.mock('react', async (importOriginal) => {
  const react = await importOriginal<typeof import('react')>();
  return {
    ...react,
    useEffect: (effect: () => void | (() => void)) => {
      clock.effect = effect;
    },
    useState: (initial: number | (() => number)) => [
      typeof initial === 'function' ? initial() : initial,
      clock.update,
    ],
  };
});

const start = Date.parse('2026-12-11T05:00:00Z');
const defaultPeriod = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: new Date(start).toISOString(),
  validUntil: new Date(start + 4_000).toISOString(),
} satisfies Membership;

function renderClock(membership: Membership = defaultPeriod, now?: number) {
  renderToStaticMarkup(
    <PremiumMembership
      account={{ status: 'ready', membership }}
      checkout="idle"
      now={now}
      onStartCheckout={vi.fn()}
      onRefreshMembership={vi.fn()}
    />,
  );
  return clock.effect?.();
}

function fakeBrowserTime(time: number) {
  vi.useFakeTimers();
  vi.setSystemTime(time);
  const window = Object.assign(new EventTarget(), { setTimeout, clearTimeout });
  const document = new EventTarget();
  vi.stubGlobal('window', window);
  vi.stubGlobal('document', document);
  return { window, document };
}

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  clock.update.mockClear();
});

test('checks the clock at the exact expiry and removes listeners on unmount', () => {
  const { window, document } = fakeBrowserTime(start);
  const cleanup = renderClock();
  expect(clock.update).toHaveBeenLastCalledWith(start);
  vi.advanceTimersByTime(3_999);
  expect(clock.update).toHaveBeenCalledTimes(1);
  vi.advanceTimersByTime(1);
  expect(clock.update).toHaveBeenLastCalledWith(start + 4_000);

  vi.setSystemTime(start + 6_000);
  document.dispatchEvent(new Event('visibilitychange'));
  window.dispatchEvent(new Event('focus'));
  expect(clock.update).toHaveBeenCalledTimes(4);
  cleanup?.();
  document.dispatchEvent(new Event('visibilitychange'));
  window.dispatchEvent(new Event('focus'));
  expect(clock.update).toHaveBeenCalledTimes(4);
  expect(vi.getTimerCount()).toBe(0);
});

test('wakes at the start of a confirmed future period and then at expiry', () => {
  fakeBrowserTime(start - 1_000);
  const cleanup = renderClock();
  vi.advanceTimersByTime(1_000);
  expect(clock.update).toHaveBeenLastCalledWith(start);
  vi.advanceTimersByTime(4_000);
  expect(clock.update).toHaveBeenLastCalledWith(start + 4_000);
  cleanup?.();
});

test('skips timers for a caller-supplied clock or an unusable period', () => {
  fakeBrowserTime(start);
  expect(renderClock(defaultPeriod, start)).toBeUndefined();
  expect(renderClock({ ...defaultPeriod, validUntil: null })).toBeUndefined();
  expect(renderClock({ ...defaultPeriod, tier: 'STANDARD' })).toBeUndefined();
  expect(clock.update).not.toHaveBeenCalled();
  expect(vi.getTimerCount()).toBe(0);
});
