// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { TripDetails } from './TripDetails';
import { badgeCount, setBadge } from '../../../shared/headless/navBadges';
import type { Booking, BookingStatus } from '../model/booking.types';

beforeEach(() => vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true));
afterEach(() => {
  act(() => setBadge('trips', 0));
  vi.unstubAllGlobals();
});

async function readTwice(first: BookingStatus, second: BookingStatus) {
  const statuses = [first, second];
  const service = {
    list: vi.fn(),
    detail: vi.fn(async () => {
      return {
        bookingId: '019af234-5100-7000-8d00-000000000002',
        status: statuses.shift() ?? second,
        paymentStatus: 'CAPTURED',
        currency: 'KRW',
        amountMinor: 55000,
      } as Booking;
    }),
  };
  const host = document.body.appendChild(document.createElement('div'));
  const root = createRoot(host);
  await act(async () =>
    root.render(
      <TripDetails
        id="019af234-5100-7000-8d00-000000000002"
        service={service}
        onClose={() => {}}
        onUnauthorized={() => {}}
      />,
    ),
  );
  const refresh = [...host.querySelectorAll('button')].find(
    (button) => button.textContent === 'Refresh order status',
  )!;
  await act(async () => refresh.click());
  act(() => root.unmount());
  host.remove();
}

test('badges Trips when a read shows the hotel has confirmed', async () => {
  await readTwice('PENDING_APPROVAL', 'CONFIRMED');
  expect(badgeCount('trips')).toBe(1);
});

test.each([
  ['CONFIRMED', 'CONFIRMED'],
  ['PENDING_APPROVAL', 'PENDING_APPROVAL'],
] as const)('stays quiet for %s then %s', async (first, second) => {
  await readTwice(first, second);
  expect(badgeCount('trips')).toBe(0);
});
