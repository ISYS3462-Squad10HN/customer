// @vitest-environment jsdom
import { afterEach, expect, test, vi } from 'vitest';
import { roomCheckoutHref } from '../features/discovery/roomList';
import {
  forgetDestination,
  rememberDestination,
  rememberedSignIn,
} from './returnDestination';
import { signInHref } from './routes';

const order = '/trips/ab004e2e-8a21-7bd0-8c15-1e33cb4d1002';
const checkout = roomCheckoutHref({
  providerId: 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1003',
  roomId: 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1004',
  branchId: 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1005',
  criteria: {
    cityCode: 'JP-TYO',
    checkInDate: '2099-01-12',
    checkOutDate: '2099-01-14',
    roomQuantity: 1,
    adults: 2,
    children: 1,
    q: 'quiet',
    matchMode: 'EXACT',
    roomTypes: ['DOUBLE_BED'],
    amenities: ['WIFI'],
  },
} as unknown as Parameters<typeof roomCheckoutHref>[0])!;

afterEach(() => {
  localStorage.clear();
  vi.restoreAllMocks();
});

test.each([order, order + '?source=inbox', '/inbox', checkout])(
  'keeps the destination %s for the tab that opens the email',
  (href) => {
    rememberDestination(signInHref(href));
    expect(rememberedSignIn()).toBe(signInHref(href));
  },
);

test.each([
  ['no destination', '/register'],
  ['a public page', signInHref('/search?city=Seoul')],
  ['an activation link', signInHref('/activate#token=A.abc')],
  ['another site', signInHref('https://example.org/trips')],
  ['another site without a scheme', signInHref('//example.org/trips')],
  ['a payment recovery', signInHref('/checkout?reconcile=ab004e2e')],
  [
    'a payment return',
    signInHref(checkout + '&payment_intent_client_secret=synthetic'),
  ],
])('saves nothing for %s, and forgets the earlier destination', (_, href) => {
  rememberDestination(signInHref(order));
  rememberDestination(href);
  expect(localStorage).toHaveLength(0);
  expect(rememberedSignIn()).toBe('/sign-in');
});

test('never saves the part after #', () => {
  rememberDestination(signInHref(order + '#token=synthetic'));
  expect(JSON.stringify({ ...localStorage })).not.toContain('synthetic');
  expect(rememberedSignIn()).toBe(signInHref(order));
});

test('a destination ends after an hour', () => {
  rememberDestination(signInHref(order), 1000);
  expect(rememberedSignIn(1000 + 60 * 60 * 1000 - 1)).toBe(signInHref(order));
  expect(rememberedSignIn(1000 + 60 * 60 * 1000)).toBe('/sign-in');
  expect(localStorage).toHaveLength(0);
});

test.each([
  'broken',
  'null',
  '{"href":"//example.org/trips","until":9e15}',
  JSON.stringify({ href: 'https://example.org', until: Date.now() + 1000 }),
  JSON.stringify({ href: '/activate#token=a', until: Date.now() + 1000 }),
])('a saved value that somebody changed (%s) leads nowhere', (value) => {
  localStorage.setItem('roomscanner:return', value);
  expect(rememberedSignIn()).toBe('/sign-in');
});

test('blocked storage falls back to plain sign-in', () => {
  const blocked = () => {
    throw new DOMException('blocked', 'SecurityError');
  };
  vi.spyOn(Storage.prototype, 'getItem').mockImplementation(blocked);
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(blocked);
  vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(blocked);
  rememberDestination(signInHref(order));
  expect(rememberedSignIn()).toBe('/sign-in');
  forgetDestination();
});
