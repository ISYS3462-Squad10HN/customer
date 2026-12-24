import { expect, test, vi } from 'vitest';
import { badgeCount, setBadge, subscribeBadges } from './navBadges';

test('a feature publishes a count that the nav reads and is notified about', () => {
  const change = vi.fn();
  const stop = subscribeBadges(change);
  setBadge('inbox', 3);
  expect(badgeCount('inbox')).toBe(3);
  expect(change).toHaveBeenCalledTimes(1);
  setBadge('inbox', 3);
  expect(change).toHaveBeenCalledTimes(1);
  setBadge('inbox', 0);
  expect(badgeCount('inbox')).toBe(0);
  stop();
  setBadge('inbox', 5);
  expect(change).toHaveBeenCalledTimes(2);
  setBadge('inbox', 0);
});

test('negative or fractional counts are not shown', () => {
  setBadge('trips', -2);
  expect(badgeCount('trips')).toBe(0);
  setBadge('trips', 2.7);
  expect(badgeCount('trips')).toBe(2);
  setBadge('trips', 0);
});
