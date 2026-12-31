// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import {
  bookingId,
  catalogue,
  reviewId,
  sampleReview,
} from '../../examples/reviews/fixtures';
import { portalSession } from '../features/sign-in/session';
import { browserHref, navigate } from './navigation';
import { PortalRoot } from './PortalRoot';

const owner = '019af234-5100-7000-8d00-000000000002';
const detail = `/api/reviews/${reviewId}`;
const screen = `/account/reviews/${reviewId}`;
const sent = vi.fn<typeof fetch>();
let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('fetch', sent);
  vi.stubGlobal('matchMedia', () => ({
    matches: true,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
  vi.stubEnv('VITE_PRIVATE_REVIEWS', 'true');
  Object.defineProperty(HTMLDialogElement.prototype, 'showModal', {
    value(this: HTMLDialogElement) {
      this.open = true;
    },
    configurable: true,
  });
  Object.defineProperty(HTMLDialogElement.prototype, 'close', {
    value(this: HTMLDialogElement) {
      this.open = false;
    },
    configurable: true,
  });
});

afterEach(async () => {
  await act(async () => root.unmount());
  portalSession.signOut();
  host.remove();
  history.replaceState(null, '', '/');
  sent.mockReset();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
});

async function open(path: string) {
  history.replaceState(null, '', path);
  portalSession.signIn({
    accessToken: 'synthetic-review-session',
    expiresInSeconds: 900,
    customerId: owner,
    role: 'CUSTOMER',
  });
  await act(async () => root.render(<PortalRoot />));
}

async function press(text: string) {
  const button = [
    ...host.querySelectorAll<HTMLButtonElement>('main button'),
  ].find((item) => item.textContent?.trim() === text);
  expect(button, host.textContent ?? '').toBeTruthy();
  await act(async () => button!.click());
}

function change(input: HTMLSelectElement | HTMLTextAreaElement, value: string) {
  const prototype =
    input instanceof HTMLSelectElement
      ? HTMLSelectElement.prototype
      : HTMLTextAreaElement.prototype;
  Object.getOwnPropertyDescriptor(prototype, 'value')!.set!.call(input, value);
  input.dispatchEvent(
    new Event(input instanceof HTMLSelectElement ? 'change' : 'input', {
      bubbles: true,
    }),
  );
}

test('normal signed-in portal lists, gets, patches and archives using bearer requests', async () => {
  let active = true;
  let review = sampleReview;
  sent.mockImplementation(async (input, init) => {
    const path = String(input);
    if (path === '/api/reviews/feedback-options')
      return Response.json(catalogue);
    if (path.startsWith('/api/reviews?'))
      return Response.json({ items: active ? [review] : [], nextCursor: null });
    if (path === detail && init?.method === 'PATCH') {
      const patch = JSON.parse(String(init.body));
      review = { ...review, comment: patch.comment };
      return Response.json(review);
    }
    if (path === detail && init?.method === 'DELETE') {
      active = false;
      return new Response(null, { status: 204 });
    }
    if (path === detail && active) return Response.json(review);
    return new Response(null, { status: 503 });
  });
  await open('/account');
  const reviews = host.querySelector<HTMLAnchorElement>(
    'main a[href="/account/reviews"]',
  );
  expect(reviews?.textContent?.trim()).toBe('My reviews');
  await act(async () => reviews!.click());
  expect(browserHref()).toBe('/account/reviews');
  expect(host.textContent).toContain(sampleReview.comment);
  await act(async () => navigate(screen));
  expect(host.textContent).toContain('My review');
  await act(async () => navigate(screen + '/edit'));
  const comment = host.querySelector<HTMLTextAreaElement>('main textarea')!;
  expect(comment.value).toBe(sampleReview.comment);
  await act(async () =>
    change(comment, 'Updated review from the normal portal.'),
  );
  await press('Save changes');
  expect(browserHref()).toBe(screen);
  expect(host.textContent).toContain('Updated review from the normal portal.');
  await press('Remove review');
  await press('Confirm removal');
  expect(browserHref()).toBe('/account/reviews');
  expect(host.textContent).toContain('You have no active reviews');
  const reviewRequests = sent.mock.calls.filter(([path]) =>
    String(path).startsWith('/api/reviews'),
  );
  expect(reviewRequests.map(([, init]) => init?.method)).toEqual(
    expect.arrayContaining(['GET', 'PATCH', 'DELETE']),
  );
  for (const [, init] of reviewRequests) {
    expect(new Headers(init?.headers).get('Authorization')).toBe(
      'Bearer synthetic-review-session',
    );
    expect(init?.cache).toBe('no-store');
    expect(init?.redirect).toBe('error');
  }
});

test('draft submits only on customer action and keeps it after known eligibility unavailability', async () => {
  let writes = 0;
  sent.mockImplementation(async (input, init) => {
    const path = String(input);
    if (path === '/api/reviews/feedback-options')
      return Response.json(catalogue);
    if (path === '/api/reviews' && init?.method === 'POST') {
      writes += 1;
      if (writes === 1)
        return Response.json(
          {
            code: 'REVIEW_ELIGIBILITY_UNAVAILABLE',
            message: 'Not saved',
            traceId: 'fixture',
          },
          { status: 503 },
        );
      const payload = JSON.parse(String(init.body));
      expect(payload.bookingId).toBe(bookingId);
      return Response.json(
        { ...sampleReview, overall: payload.overall, comment: payload.comment },
        { status: 201 },
      );
    }
    if (path === detail) return Response.json(sampleReview);
    return new Response(null, { status: 503 });
  });
  await open(`/trips/${bookingId}/review`);
  expect(host.textContent).toContain('Drafting does not confirm eligibility');
  expect(writes).toBe(0);
  const overall = host.querySelector<HTMLSelectElement>(
    'select[id$="-overall"]',
  )!;
  const comment = host.querySelector<HTMLTextAreaElement>('main textarea')!;
  await act(async () => {
    change(overall, '4');
    change(comment, 'Draft retained when eligibility is unavailable.');
  });
  await press('Check and publish review');
  expect(writes).toBe(1);
  expect(comment.value).toBe('Draft retained when eligibility is unavailable.');
  expect(host.textContent).toContain('temporarily unavailable');
  await press('Check and publish review');
  expect(writes).toBe(2);
  expect(browserHref()).toBe(screen);
});

test('feature disabled does not fetch private Reviews from the standard portal', async () => {
  vi.stubEnv('VITE_PRIVATE_REVIEWS', 'false');
  sent.mockResolvedValue(new Response(null, { status: 503 }));
  await open('/account/reviews');
  expect(
    sent.mock.calls.some(([path]) => String(path).startsWith('/api/reviews')),
  ).toBe(false);
});

const paymentId = '019af234-5100-7000-8d00-000000000009';
const trip = {
  bookingId,
  providerId: owner,
  roomId: reviewId,
  paymentId,
  checkInDate: '2027-01-01',
  checkOutDate: '2027-01-02',
  roomQuantity: 1,
  adults: 1,
  children: 0,
  currency: 'JPY',
  amountMinor: 7000,
};

test.each([
  ['CONFIRMED', 'CAPTURED', true, true, false],
  ['CANCELLATION_REQUESTED', 'CAPTURED', false, true, false],
  ['CANCELLED_BY_PROVIDER', 'REFUND_PENDING', false, false, false],
  ['RECONCILING_PAYMENT', 'PROCESSING', false, false, true],
] as const)(
  'normal Trips keeps the right cancellation, review and Checkout actions for %s',
  async (status, paymentStatus, cancel, draft, checkout) => {
    sent.mockImplementation(async (path) =>
      String(path) === '/api/bookings/' + bookingId
        ? Response.json({ ...trip, status, paymentStatus })
        : new Response(null, { status: 503 }),
    );
    await open('/trips/' + bookingId);
    const buttons = [...host.querySelectorAll('button')];
    expect(buttons.some((b) => b.textContent === 'Request cancellation')).toBe(
      cancel,
    );
    expect(
      host.querySelector('a[href="/trips/' + bookingId + '/review"]') !== null,
    ).toBe(draft);
    expect(
      host.querySelector('a[href="/checkout?reconcile=' + bookingId + '"]') !==
        null,
    ).toBe(checkout);
  },
);

test.each(['REFUND_PENDING', 'REFUND_FAILED', 'REFUNDED', 'foreign'] as const)(
  'reads a cancelled booking and its owned payment independently: %s',
  async (outcome) => {
    sent.mockImplementation(async (path, init) => {
      if (String(path) === '/api/bookings/' + bookingId)
        return Response.json({
          ...trip,
          status: 'CANCELLED_BY_CUSTOMER',
          paymentStatus: 'CAPTURED',
        });
      if (String(path) === '/api/payments/' + paymentId) {
        expect(new Headers(init?.headers).get('Authorization')).toBe(
          'Bearer synthetic-review-session',
        );
        return Response.json({
          ...trip,
          bookingId: outcome === 'foreign' ? owner : bookingId,
          purpose: 'BOOKING',
          status: outcome === 'foreign' ? 'REFUNDED' : outcome,
        });
      }
      return new Response(null, { status: 503 });
    });
    await open('/trips/' + bookingId);
    expect(host.textContent).toContain('Cancelled by customer');
    const label = {
      REFUND_PENDING: 'Refund pending',
      REFUND_FAILED: 'Refund failed',
      REFUNDED: 'Refunded',
      foreign: 'Latest payment status unavailable',
    }[outcome];
    expect(
      host.querySelector('.trips-states dd[aria-live]')?.textContent,
    ).toContain(label);
  },
);
