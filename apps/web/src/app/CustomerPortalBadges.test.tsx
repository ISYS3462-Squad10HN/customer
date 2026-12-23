// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, test, vi } from 'vitest';
import { CustomerPortal } from './CustomerPortal';
import { badgeCount, setBadge } from '../shared/headless/navBadges';

const login = (sessionKey: string) =>
  ({
    status: 'signed-in',
    admin: false,
    premium: false,
    sessionKey,
    bookings: {
      list: async () => ({ items: [], nextCursor: null }),
      detail: vi.fn(),
    },
  }) as unknown as Parameters<typeof CustomerPortal>[0]['session'];

test('one account never sees the previous account’s counts', async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const root = createRoot(
    document.body.appendChild(document.createElement('div')),
  );
  await act(async () => root.render(<CustomerPortal session={login('a')} />));
  act(() => setBadge('inbox', 4));
  await act(async () => root.render(<CustomerPortal session={login('b')} />));
  expect(badgeCount('inbox')).toBe(0);
  act(() => setBadge('trips', 1));
  await act(async () => root.render(<CustomerPortal />));
  expect(badgeCount('trips')).toBe(0);
  act(() => root.unmount());
  vi.unstubAllGlobals();
});
