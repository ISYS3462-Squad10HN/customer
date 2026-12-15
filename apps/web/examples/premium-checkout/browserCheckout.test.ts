// @vitest-environment jsdom
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { createFixtureCheckout } from './browserCheckout';

beforeEach(() => {
  // Two checkout instances share an origin and the browser's exclusive lock.
  let tail = Promise.resolve();
  vi.stubGlobal('navigator', {
    locks: {
      request: vi.fn((_name: string, run: () => Promise<void>) => {
        tail = tail.then(run);
        return tail;
      }),
    },
  });
});

afterEach(() => {
  localStorage.clear();
  vi.unstubAllGlobals();
});

test('a fresh tab after a lost reply can only recover the original attempt', async () => {
  const request = vi
    .fn()
    .mockRejectedValueOnce(new Error('Lost reply'))
    .mockResolvedValue('pending');
  const first = createFixtureCheckout('demo', request);
  await first.start();
  const key = first.getAttemptKey();
  expect(key).toBeTruthy();
  // A fresh tab has its own empty sessionStorage.
  sessionStorage.clear();
  const second = createFixtureCheckout('demo', request);
  expect(second.getSnapshot()).toBe('unavailable');
  await second.start();
  expect(request).toHaveBeenCalledOnce();
  await second.recover();
  expect(request.mock.calls).toEqual([[key], [key]]);
  expect(second.getSnapshot()).toBe('pending');
});

test('two tabs starting together claim once and another customer is independent', async () => {
  const request = vi.fn().mockResolvedValue('pending');
  const first = createFixtureCheckout('demo', request);
  const second = createFixtureCheckout('demo', request);
  await Promise.all([first.start(), second.start()]);
  expect(request).toHaveBeenCalledOnce();
  expect(navigator.locks.request).toHaveBeenCalledTimes(2);
  expect(first.getSnapshot()).toBe('pending');
  expect(second.getSnapshot()).toBe('unavailable');
  expect(second.getAttemptKey()).toBe(first.getAttemptKey());
  const other = createFixtureCheckout('other', request);
  await other.start();
  expect(other.getAttemptKey()).not.toBe(first.getAttemptKey());
  expect(request).toHaveBeenCalledTimes(2);
});

test('a storage change updates the other tab and an old cancellation cannot release a new key', async () => {
  const request = vi.fn().mockResolvedValue('pending');
  const first = createFixtureCheckout('demo', request);
  const other = createFixtureCheckout('demo', request);
  const unsubscribe = other.subscribe(vi.fn());
  try {
    await first.start();
    const original = first.getAttemptKey()!;
    const changed = () =>
      window.dispatchEvent(
        new StorageEvent('storage', { key: localStorage.key(0) }),
      );
    changed();
    expect(other.getSnapshot()).toBe('unavailable');
    await first.paymentFailed(original, 'cancelled');
    await first.start();
    changed();
    await other.paymentFailed(original, 'declined');
    expect(other.getAttemptKey()).toBe(first.getAttemptKey());
    expect(other.getAttemptKey()).not.toBe(original);
    await first.membershipChecked(
      {
        tier: 'PREMIUM',
        status: 'ACTIVE',
        startedAt: '2026-12-01T00:00:00Z',
        validUntil: '2027-12-01T00:00:00Z',
      },
      Date.parse('2026-12-15T00:00:00Z'),
    );
    changed();
    expect(other.getSnapshot()).toBe('storage-error');
    await other.start();
    expect(request).toHaveBeenCalledTimes(2);
  } finally {
    unsubscribe();
  }
});

test('missing or denied lock access pauses checkout without an unlocked request', async () => {
  const request = vi.fn();
  const first = createFixtureCheckout('demo', request);
  vi.mocked(navigator.locks.request).mockRejectedValueOnce(
    new Error('Lock denied'),
  );
  await first.start();
  expect(first.getSnapshot()).toBe('storage-error');
  vi.stubGlobal('navigator', {});
  const second = createFixtureCheckout('demo', request);
  expect(second.getSnapshot()).toBe('storage-error');
  expect(request).not.toHaveBeenCalled();
});
