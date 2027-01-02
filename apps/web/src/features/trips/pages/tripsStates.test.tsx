// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { TripsPage } from './TripsPage';
import { TripCard } from '../components/TripCard';
import { TripDetails } from '../components/TripDetails';
import { RecentOrderUpdates } from '../components/RecentOrderUpdates';
import type { Booking } from '../model/booking.types';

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

const emptyService = {
  list: vi.fn(async () => ({ items: [], nextCursor: null })),
  detail: vi.fn(),
};
const pendingService = {
  list: vi.fn(() => new Promise<never>(() => {})),
  detail: vi.fn(),
};

test('shows a skeleton while bookings load', async () => {
  await act(async () => root.render(<TripsPage service={pendingService} />));
  // The label is outside the busy rows, so it is read at once.
  const status = host.querySelector('.rs-visually-hidden[role="status"]');
  expect(status?.textContent).toBe('Loading bookings…');
  expect(status?.closest('[aria-busy]')).toBeNull();
  expect(status?.nextElementSibling?.className).toBe('rs-skeleton');
  expect(status?.nextElementSibling?.getAttribute('aria-busy')).toBe('true');
  // Only a loading message is a status. The standing note about order recovery is
  // read with the page, not announced over it.
  const announced = [...host.querySelectorAll('[role="status"]')]
    .map((node) => node.textContent)
    .filter(Boolean);
  expect(announced).toEqual(['Loading bookings…']);
  expect(host.textContent).toContain(
    'Recent order recovery is not connected yet',
  );
});

test('offers a room search when a group is empty', async () => {
  await act(async () => root.render(<TripsPage service={emptyService} />));
  const empty = host.querySelector('.rs-state--empty')!;
  expect(empty.textContent).toContain('No bookings in this group');
  expect(empty.querySelector('a')?.getAttribute('href')).toBe('/search');
});

test('announces detail and recent order reads outside busy panels', async () => {
  const service = {
    ...emptyService,
    detail: () => new Promise<never>(() => {}),
    recent: () => new Promise<never>(() => {}),
  };
  const noop = () => {};
  await act(async () =>
    root.render(
      <>
        <TripDetails
          id="order"
          service={service}
          onClose={noop}
          onUnauthorized={noop}
        />
        <RecentOrderUpdates
          service={service}
          onOpen={noop}
          onUnauthorized={noop}
        />
      </>,
    ),
  );
  for (const label of [
    'Checking latest order status…',
    'Checking recent updates…',
  ]) {
    const status = [...host.querySelectorAll('[role="status"]')].find(
      (element) => element.textContent === label,
    );
    expect(status).toBeDefined();
    expect(status?.closest('[aria-busy="true"]')).toBeNull();
    expect(status?.nextElementSibling?.getAttribute('aria-busy')).toBe('true');
  }
});

test('says when the device is offline', async () => {
  vi.spyOn(window.navigator, 'onLine', 'get').mockReturnValue(false);
  await act(async () => root.render(<TripsPage service={emptyService} />));
  expect(host.querySelector('.rs-state--offline')).not.toBeNull();
});

test('right aligns the booking total', async () => {
  const booking = {
    bookingId: '11111111-1111-4111-8111-111111111111',
    status: 'CONFIRMED',
    paymentStatus: 'CAPTURED',
    currency: 'USD',
    amountMinor: 11475,
  } as Booking;
  await act(async () =>
    root.render(
      <table>
        <tbody>
          <TripCard booking={booking} onOpen={() => {}} />
        </tbody>
      </table>,
    ),
  );
  expect(host.querySelector('strong.rs-digits')?.textContent).toMatch(
    /USD\s114\.75/,
  );
});
