import {
  Children,
  isValidElement,
  useCallback,
  useLayoutEffect,
  useRef,
  useState,
} from 'react';
import type { ReactElement, ReactNode } from 'react';
import { afterEach, expect, test, vi } from 'vitest';
import { TripsPage } from '../pages/TripsPage';
import { TripsOrderRoute } from '../pages/TripsRoutes';
import { TripCard } from './TripCard';
import { TripGroupTabs } from './TripGroupTabs';
import { useTrips } from '../hooks/useTrips';
import type { Booking } from '../model/booking.types';

vi.mock('react', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react')>()),
  useState: vi.fn(),
  useRef: vi.fn(),
  useCallback: vi.fn(),
  useLayoutEffect: vi.fn(),
  useEffect: vi.fn(),
  useContext: vi.fn(),
}));
vi.mock('../hooks/useTrips', () => ({ useTrips: vi.fn() }));

type View = ReactElement<Record<string, unknown>>;
function elements(node: ReactNode): View[] {
  return Children.toArray(node).flatMap((child) => {
    if (!isValidElement<Record<string, unknown>>(child)) return [];
    return [child, ...elements(child.props.children as ReactNode)];
  });
}
function find(node: ReactNode, name: string): View {
  const element = elements(node).find((child) =>
    typeof child.type === 'string'
      ? child.type === name
      : typeof child.type === 'function' && child.type.name === name,
  );
  if (!element) throw new Error(`Missing view ${name}`);
  return element;
}
function call(view: View, event: string, ...args: unknown[]) {
  (view.props[event] as (...args: unknown[]) => void)(...args);
}
function invoke(view: View): ReactNode {
  return (view.type as (props: Record<string, unknown>) => ReactNode)(
    view.props,
  );
}

// Deterministic component callbacks and ref/effect coordination, not a DOM emulator.
// The matching browser focus and account-switch journeys are checked separately.
function driver(renderView: () => ReactNode) {
  const slots: unknown[] = [];
  let index = 0;
  let effects: Array<() => unknown> = [];
  return {
    render() {
      index = 0;
      effects = [];
      vi.mocked(useState).mockImplementation((initial?: unknown) => {
        const slot = index++;
        if (!(slot in slots)) slots[slot] = initial;
        return [
          slots[slot],
          (next: unknown) => {
            slots[slot] = typeof next === 'function' ? next(slots[slot]) : next;
          },
        ] as ReturnType<typeof useState>;
      });
      vi.mocked(useRef).mockImplementation((initial: unknown) => {
        const slot = index++;
        if (!(slot in slots)) slots[slot] = { current: initial };
        return slots[slot] as ReturnType<typeof useRef>;
      });
      vi.mocked(useCallback).mockImplementation((callback) => callback);
      vi.mocked(useLayoutEffect).mockImplementation((effect) => {
        effects.push(effect);
      });
      return renderView();
    },
    flush() {
      effects.forEach((effect) => effect());
    },
  };
}

class FocusTarget {
  isConnected = true;
  focus = vi.fn(() => {
    doc.activeElement = this;
  });
}
const doc = {
  activeElement: null as FocusTarget | null,
  body: new FocusTarget(),
};
const service = { list: vi.fn(), detail: vi.fn() };
const order: Booking = {
  bookingId: '019af234-5100-7000-8d00-000000000002',
  providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
  roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
  checkInDate: '2027-01-12',
  checkOutDate: '2027-01-13',
  roomQuantity: 1,
  adults: 2,
  children: 0,
  status: 'PENDING_APPROVAL',
  paymentStatus: 'CAPTURED',
  currency: 'KRW',
  amountMinor: 55000,
};
afterEach(() => {
  vi.unstubAllGlobals();
  vi.clearAllMocks();
  doc.activeElement = null;
});
function session(onBookingOpen?: (id: string) => void) {
  vi.stubGlobal('document', doc);
  vi.stubGlobal('HTMLElement', FocusTarget);
  const root = driver(() => TripsPage({ service, onBookingOpen }));
  const sessionView = root.render() as View;
  return driver(() => invoke(sessionView));
}
function bind(view: View, target: unknown) {
  (view.props.ref as { current: unknown }).current = target;
}

test('the list route opens the shared order destination instead of inline details', () => {
  const navigate = vi.fn();
  const app = session(navigate);
  let view = app.render();
  call(find(view, 'GroupBookings'), 'onOpen', order.bookingId);
  view = app.render();
  expect(navigate).toHaveBeenCalledWith(order.bookingId);
  expect(
    elements(view).some(
      (e) => typeof e.type === 'function' && e.type.name === 'TripDetails',
    ),
  ).toBe(false);
});

test('the owned route closes through navigation and clears content on session refusal', () => {
  vi.stubGlobal('document', doc);
  const navigate = vi.fn();
  const props = {
    href: `/trips/${order.bookingId}`,
    navigate,
    service,
    sessionKey: 'login-a',
  };
  const app = driver(() => invoke(TripsOrderRoute(props) as View));
  let view = app.render();
  const heading = new FocusTarget();
  bind(find(view, 'h1'), heading);
  call(find(view, 'TripDetails'), 'onClose');
  expect(navigate).toHaveBeenCalledWith('/trips');
  call(find(view, 'TripDetails'), 'onUnauthorized');
  expect(heading.focus).toHaveBeenCalledOnce();
  view = app.render();
  expect(find(view, 'ReadStatus').props.error).toBe('unauthorized');
  expect(
    elements(view).some(
      (e) => typeof e.type === 'function' && e.type.name === 'TripDetails',
    ),
  ).toBe(false);
});

test.each(['identity', 'service'] as const)(
  'the owned route drops the previous deep link after an in-place %s change',
  (changed) => {
    const props = {
      href: `/trips/${order.bookingId}`,
      navigate: vi.fn(),
      service,
      sessionKey: 'login-a',
    };
    const app = driver(() => invoke(TripsOrderRoute(props) as View));
    expect(find(app.render(), 'TripDetails').props.id).toBe(order.bookingId);
    if (changed === 'identity') props.sessionKey = 'login-b';
    else props.service = { list: vi.fn(), detail: vi.fn() };
    const view = app.render();
    expect(
      elements(view).some(
        (e) => typeof e.type === 'function' && e.type.name === 'TripDetails',
      ),
    ).toBe(false);
    expect(find(view, 'p').props.children).toContain('Your session changed');
    expect(find(app.render(), 'p').props.children).toContain(
      'Your session changed',
    );
  },
);

test('row and group controls pass the selected booking and group to their owners', () => {
  const onOpen = vi.fn();
  const onChange = vi.fn();
  call(find(TripCard({ booking: order, onOpen }), 'button'), 'onClick');
  expect(onOpen).toHaveBeenCalledWith(order.bookingId);
  const buttons = elements(TripGroupTabs({ group: 'PAST', onChange })).filter(
    (e) => e.type === 'button',
  );
  call(buttons[1]!, 'onClick');
  expect(onChange).toHaveBeenCalledWith('NOT_REVIEWED');
});

test('details close returns focus to the opener or persistent title; group change clears selection', () => {
  const app = session();
  const opener = new FocusTarget();
  const title = new FocusTarget();
  let view = app.render();
  bind(find(view, 'h1'), title);
  doc.activeElement = opener;
  call(find(view, 'GroupBookings'), 'onOpen', order.bookingId);
  view = app.render();
  expect(find(view, 'TripDetails').props.id).toBe(order.bookingId);
  call(find(view, 'TripDetails'), 'onClose');
  expect(opener.focus).toHaveBeenCalledOnce();
  view = app.render();
  call(find(view, 'GroupBookings'), 'onOpen', order.bookingId);
  view = app.render();
  opener.isConnected = false;
  call(find(view, 'TripDetails'), 'onClose');
  expect(title.focus).toHaveBeenCalledOnce();
  view = app.render();
  doc.activeElement = null;
  call(find(view, 'GroupBookings'), 'onOpen', order.bookingId);
  view = app.render();
  call(find(view, 'TripGroupTabs'), 'onChange', 'PAST');
  view = app.render();
  expect(find(view, 'GroupBookings').props.group).toBe('PAST');
  expect(
    elements(view).some(
      (e) => typeof e.type === 'function' && e.type.name === 'TripDetails',
    ),
  ).toBe(false);
});

test('a session refusal clears selected details and every booking surface, then focuses the title', () => {
  const app = session();
  const title = new FocusTarget();
  let view = app.render();
  bind(find(view, 'h1'), title);
  call(find(view, 'GroupBookings'), 'onOpen', order.bookingId);
  view = app.render();
  call(find(view, 'TripDetails'), 'onUnauthorized');
  view = app.render();
  expect(find(view, 'ReadStatus').props.error).toBe('unauthorized');
  expect(
    elements(view).some(
      (e) =>
        typeof e.type === 'function' &&
        ['GroupBookings', 'TripDetails', 'RecentOrderUpdates'].includes(
          e.type.name,
        ),
    ),
  ).toBe(false);
  expect(title.focus).toHaveBeenCalledOnce();
});

test('paging keeps its control during loading and reaches the new row after terminal removal', () => {
  const app = session();
  const groupView = find(app.render(), 'GroupBookings');
  const group = driver(() => invoke(groupView));
  const loadMore = vi.fn();
  const refresh = vi.fn();
  const retry = vi.fn();
  const state = {
    items: [order],
    partial: false,
    error: undefined,
    loading: false,
    loadingMore: false,
    hasMore: true,
    loadMore,
    refresh,
    retry,
  };
  vi.mocked(useTrips).mockReturnValue(state);
  let view = group.render();
  const control = new FocusTarget();
  const firstNew = new FocusTarget();
  const heading = new FocusTarget();
  bind(find(view, 'section'), {
    querySelectorAll: () => [new FocusTarget(), firstNew],
  });
  bind(find(view, 'h2'), heading);
  const more = elements(view).find(
    (e) => e.type === 'button' && e.props.children === 'Load more',
  )!;
  call(more, 'ref', control);
  doc.activeElement = control;
  call(more, 'onClick');
  expect(loadMore).toHaveBeenCalledOnce();
  expect(control.focus).not.toHaveBeenCalled();
  vi.mocked(useTrips).mockReturnValue({
    ...state,
    loading: true,
    loadingMore: true,
    hasMore: false,
  });
  const pending = group.render();
  group.flush();
  expect(firstNew.focus).not.toHaveBeenCalled();
  const pendingControl = elements(pending).find(
    (e) => e.type === 'button' && e.props.children === 'Loading more…',
  )!;
  call(pendingControl, 'onClick');
  expect(loadMore).toHaveBeenCalledOnce();
  vi.mocked(useTrips).mockReturnValue({
    ...state,
    items: [order, { ...order, bookingId: order.roomId }],
    hasMore: false,
  });
  call(more, 'ref', null);
  doc.activeElement = doc.body;
  view = group.render();
  group.flush();
  expect(firstNew.focus).toHaveBeenCalledOnce();
  expect(heading.focus).not.toHaveBeenCalled();
  expect(
    elements(view).some(
      (e) => e.type === 'button' && e.props.children === 'Load more',
    ),
  ).toBe(false);
  call(find(view, 'button'), 'onClick');
  expect(refresh).toHaveBeenCalledOnce();
  expect(heading.focus).toHaveBeenCalledOnce();
});
