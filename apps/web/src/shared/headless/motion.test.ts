// @vitest-environment jsdom
import { afterEach, expect, test, vi } from 'vitest';
import { countAt, flyTo, leave, prefersReducedMotion } from './motion';

const reduce = (matches: boolean) =>
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: query.includes('reduce') && matches,
  }));

afterEach(() => vi.unstubAllGlobals());

test('count-up eases from the start value and lands exactly on the target', () => {
  expect(countAt(0, 120, 0)).toBe(0);
  expect(countAt(0, 120, 1)).toBe(120);
  const mid = countAt(0, 120, 0.5);
  expect(mid).toBeGreaterThan(60);
  expect(mid).toBeLessThan(120);
  expect(Number.isInteger(mid)).toBe(true);
});

test('reduced motion is read from the user preference', () => {
  reduce(true);
  expect(prefersReducedMotion()).toBe(true);
  reduce(false);
  expect(prefersReducedMotion()).toBe(false);
});

test('leaving item resolves at once under reduced motion', async () => {
  reduce(true);
  const item = document.createElement('li');
  await leave(item);
  expect(item.classList.contains('rs-leaving')).toBe(true);
});

test('leaving item waits for its exit animation, with a timeout fallback', async () => {
  reduce(false);
  vi.useFakeTimers();
  const item = document.createElement('li');
  let done = false;
  void leave(item).then(() => (done = true));
  expect(item.classList.contains('rs-leaving')).toBe(true);
  await vi.advanceTimersByTimeAsync(10);
  expect(done).toBe(false);
  item.dispatchEvent(new Event('animationend'));
  await vi.advanceTimersByTimeAsync(0);
  expect(done).toBe(true);
  vi.useRealTimers();
});

test('fly-to is skipped without a target or under reduced motion', () => {
  reduce(false);
  const source = document.createElement('button');
  document.body.append(source);
  expect(flyTo(source, 'trips')).toBe(false);
  const target = document.createElement('a');
  target.dataset.flyTarget = 'trips';
  document.body.append(target);
  reduce(true);
  expect(flyTo(source, 'trips')).toBe(false);
  source.remove();
  target.remove();
});

test('a leaving item ignores the slide and resolves after the collapse', async () => {
  reduce(false);
  vi.useFakeTimers();
  const item = document.createElement('li');
  let done = false;
  void leave(item).then(() => (done = true));
  const slide = Object.assign(new Event('animationend'), {
    animationName: 'rs-leave-right',
  });
  item.dispatchEvent(slide);
  await vi.advanceTimersByTimeAsync(0);
  expect(done).toBe(false);
  item.dispatchEvent(
    Object.assign(new Event('animationend'), { animationName: 'rs-collapse' }),
  );
  await vi.advanceTimersByTimeAsync(0);
  expect(done).toBe(true);
  vi.useRealTimers();
});
