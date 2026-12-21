// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { SuggestionHistory } from './SuggestionHistory';
import { badgeCount } from '../../shared/headless/navBadges';

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

async function show(load: () => Promise<readonly never[]>, premium = true) {
  const source = { load, subscribe: () => () => {} };
  await act(async () =>
    root.render(
      <SuggestionHistory
        premium={premium}
        source={source}
        onSearch={() => {}}
      />,
    ),
  );
}

test('shows a skeleton while the inbox loads', async () => {
  await show(() => new Promise<never>(() => {}));
  expect(host.querySelector('.rs-skeleton')).not.toBeNull();
});

test.each([true, false])(
  'offers a room search from an empty inbox (premium: %s)',
  async (premium) => {
    await show(async () => [], premium);
    expect(host.querySelector('.rs-state--empty a')?.getAttribute('href')).toBe(
      '/search',
    );
  },
);

test('shows one retry action when the inbox fails', async () => {
  await show(async () => {
    throw new Error('down');
  });
  const error = host.querySelector('.rs-state--error')!;
  expect(error.querySelectorAll('button')).toHaveLength(1);
});

test('says when the device is offline', async () => {
  vi.spyOn(window.navigator, 'onLine', 'get').mockReturnValue(false);
  await show(async () => []);
  expect(host.querySelector('.rs-state--offline')).not.toBeNull();
});

test('publishes the unread count of what the inbox shows', async () => {
  const unread = (notificationId: string, type: string) => ({
    notificationId,
    type,
    read: false,
  });
  const items = [
    unread('a', 'BOOKING_CONFIRMED'),
    unread('a', 'BOOKING_CONFIRMED'),
    unread('b', 'EVENT_ROOMS_SUGGESTED'),
    { notificationId: 'c', type: 'REFUND_COMPLETED', read: true },
    unread('d', 'UNKNOWN'),
  ] as unknown as readonly never[];
  await show(async () => items);
  expect(badgeCount('inbox')).toBe(2);
  await show(async () => items, false);
  expect(badgeCount('inbox')).toBe(1);
});
