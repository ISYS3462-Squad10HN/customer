// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { CustomerPortal } from './CustomerPortal';
import { navigate } from './navigation';
import {
  createFixture,
  bookingId,
  eligibleBooking,
  reviewId,
  sampleReview,
} from '../../examples/reviews/fixtures';
import type { Booking } from '../features/trips/model/booking.types';
import { BookingReadError } from '../features/trips/services/bookingService';
import { ReviewFailure } from '../features/reviews/service';
import type {
  Review,
  ReviewPatch,
  ReviewWrite,
} from '../features/reviews/model';

const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
let fixture: ReturnType<typeof createFixture>;
let bookings: ReturnType<typeof bookingSource>;
let refused = vi.fn<() => void>();
function bookingSource() {
  function snapshot(id: string): Booking {
    const review = [...fixture.rows.values()].find((r) => r.bookingId === id);
    return {
      bookingId: id,
      providerId: sampleReview.providerId,
      roomId: sampleReview.providerId,
      providerName: 'Private synthetic stay',
      roomName:
        review?.overall === 2 ? 'Fresh order snapshot' : 'Old order snapshot',
      checkInDate: '2027-01-12',
      checkOutDate: '2027-01-15',
      roomQuantity: 1,
      adults: 2,
      children: 0,
      status: 'CONFIRMED',
      paymentStatus: 'CAPTURED',
      amountMinor: 5500,
      currency: 'USD',
      reviewId: review?.reviewId ?? null,
    };
  }
  return {
    list: vi.fn(async (request: { group: string; signal: AbortSignal }) => {
      request.signal.throwIfAborted();
      const items = [bookingId, eligibleBooking]
        .map(snapshot)
        .filter((b) =>
          request.group === 'NOT_REVIEWED'
            ? !b.reviewId
            : request.group === 'PAST'
              ? !!b.reviewId
              : true,
        );
      return { items, nextCursor: null };
    }),
    detail: vi.fn(async (id: string, signal: AbortSignal) => {
      signal.throwIfAborted();
      return snapshot(id);
    }),
    recent: vi.fn(async (_signal: AbortSignal): Promise<Booking[]> => []),
  };
}
async function render(
  key = 'first',
  withReviews = true,
  premiumUntil?: string,
) {
  await act(async () =>
    root.render(
      <StrictMode>
        <CustomerPortal
          onUnauthorized={refused}
          session={{
            status: 'signed-in',
            admin: false,
            premium: true,
            sessionKey: key,
            ...(premiumUntil ? { premiumUntil } : {}),
            bookings,
            ...(withReviews
              ? {
                  reviews: {
                    service: fixture.service,
                    eligibility: fixture.eligibility,
                  },
                }
              : {}),
          }}
        />
      </StrictMode>,
    ),
  );
}
async function route(href: string) {
  await act(async () => navigate(href));
}
async function click(name: string) {
  const control = [...host.querySelectorAll<HTMLButtonElement>('button')].find(
    (n) => n.textContent === name,
  )!;
  expect(control).toBeTruthy();
  control.focus();
  await act(async () => control.click());
}
async function score(value: string) {
  const field = host.querySelector<HTMLSelectElement>('.review-form select')!;
  await act(async () => {
    field.value = value;
    field.dispatchEvent(new Event('change', { bubbles: true }));
  });
}
beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  document.body.append(host);
  root = createRoot(host);
  fixture = createFixture();
  bookings = bookingSource();
  refused = vi.fn<() => void>();
  history.replaceState(null, '', '/account/reviews');
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  history.replaceState(null, '', '/');
  vi.unstubAllGlobals();
});

test('review ports are optional and the owned routes use the supplied login', async () => {
  await render('first', false);
  expect(host.textContent).toContain('currently unavailable');
  expect(host.querySelector('.review-list')).toBeNull();
  await render();
  expect(host.querySelectorAll('[data-review-open]')).toHaveLength(2);
  await route(`/account/reviews/${reviewId}`);
  expect(host.textContent).toContain(sampleReview.comment);
  await route(`/account/reviews/${reviewId}/edit`);
  expect(host.querySelector('textarea')?.value).toBe(sampleReview.comment);
});

test('renewing Premium in the same session preserves the draft and keyboard focus', async () => {
  history.replaceState(null, '', '/account/reviews/' + reviewId + '/edit');
  await render('first', true, '2098-01-01T00:00:00Z');
  const field = host.querySelector<HTMLSelectElement>('.review-form select')!;
  expect(field.value).toBe('5');
  field.focus();
  await score('1');

  await render('first', true, '2099-01-01T00:00:00Z');
  expect(
    host.querySelector<HTMLSelectElement>('.review-form select')?.value,
  ).toBe('1');
  expect(document.activeElement).toBe(field);
  expect(fixture.rows.get(reviewId)?.overall).toBe(5);
});

test('renewal keeps an in-flight edit mounted and applies its original response once', async () => {
  const update = fixture.service.update;
  let finish!: () => Promise<void>;
  fixture.service.update = vi.fn(
    (id: string, patch: ReviewPatch, signal: AbortSignal) =>
      new Promise<Review>((resolve) => {
        finish = async () => resolve(await update(id, patch, signal));
      }),
  );
  history.replaceState(null, '', `/account/reviews/${reviewId}/edit`);
  await render('first', true, '2098-01-01T00:00:00Z');
  await score('2');
  const editor = host.querySelector('.review-form');
  await click('Save changes');
  await render('first', true, '2099-01-01T00:00:00Z');
  expect(host.querySelector('.review-form')).toBe(editor);
  expect(
    host.querySelector<HTMLSelectElement>('.review-form select')?.value,
  ).toBe('2');
  expect(fixture.rows.get(reviewId)?.overall).toBe(5);
  const push = vi.spyOn(window.history, 'pushState');
  try {
    await act(async () => finish());
    expect(location.pathname).toBe(`/account/reviews/${reviewId}`);
    expect(fixture.rows.get(reviewId)?.overall).toBe(2);
    expect(fixture.service.update).toHaveBeenCalledOnce();
    expect(push).toHaveBeenCalledOnce();
  } finally {
    push.mockRestore();
  }
});

test('owned order hands off through trusted eligibility to the same portal editor', async () => {
  fixture.eligibility = vi.fn(fixture.eligibility);
  history.replaceState(null, '', `/trips/${eligibleBooking}`);
  await render();
  const entry = host.querySelector<HTMLAnchorElement>(
    `main a[href="/trips/${eligibleBooking}/review"]`,
  )!;
  expect(entry).toBeTruthy();
  await act(async () => entry.click());
  expect(location.pathname).toBe(`/trips/${eligibleBooking}/review`);
  expect(host.querySelector('form')).toBeTruthy();
  expect(fixture.eligibility).toHaveBeenCalledWith(
    eligibleBooking,
    expect.any(AbortSignal),
  );
});

test.each(['ineligible', 'unavailable'] as const)(
  'order eligibility %s never becomes permission inferred from a date',
  async (kind) => {
    fixture.eligibility = vi.fn(async () => {
      if (kind === 'unavailable') throw new ReviewFailure('unavailable');
      return 'ineligible' as const;
    });
    history.replaceState(null, '', `/trips/${eligibleBooking}`);
    await render();
    expect(
      host.querySelector(`main a[href="/trips/${eligibleBooking}/review"]`),
    ).toBeNull();
    expect(host.textContent).toContain(
      kind === 'ineligible' ? 'not eligible' : 'could not be checked',
    );
  },
);

test('an existing review opens without pretending that current create eligibility is needed', async () => {
  fixture.eligibility = vi.fn(async () => {
    throw new ReviewFailure('unavailable');
  });
  history.replaceState(null, '', `/trips/${bookingId}`);
  await render();
  expect(
    host.querySelector(`main a[href="/account/reviews/${reviewId}"]`),
  ).toBeTruthy();
  expect(fixture.eligibility).not.toHaveBeenCalled();
});

test.each(['footer', 'booking'] as const)(
  'background create refreshes Trips and restores %s focus without changing its group or route',
  async (target) => {
    const create = fixture.service.create;
    let finish!: () => Promise<void>;
    fixture.service.create = vi.fn(
      (value: ReviewWrite, signal: AbortSignal) =>
        new Promise<Review>((resolve) => {
          finish = async () => resolve(await create(value, signal));
        }),
    );
    history.replaceState(null, '', '/trips');
    await render();
    await click('Not reviewed');
    await act(async () =>
      host
        .querySelector<HTMLButtonElement>(
          `[data-trip-open="${eligibleBooking}"]`,
        )!
        .click(),
    );
    await act(async () =>
      host
        .querySelector<HTMLAnchorElement>(
          `a[href="/trips/${eligibleBooking}/review"]`,
        )!
        .click(),
    );
    await score('5');
    await click('Publish review');
    await route('/trips');
    const before = bookings.list.mock.calls.length;
    const footer = host.querySelector<HTMLAnchorElement>('footer a')!;
    (target === 'footer'
      ? footer
      : host.querySelector<HTMLButtonElement>('[data-trip-open]')!
    ).focus();
    await act(async () => finish());
    expect(location.pathname).toBe('/trips');
    expect(host.querySelector('[aria-pressed=true]')?.textContent).toBe(
      'Not reviewed',
    );
    expect(host.textContent).toContain('No bookings in this group.');
    expect(bookings.list.mock.calls.length).toBeGreaterThan(before);
    expect(document.activeElement).toBe(
      target === 'footer' ? footer : host.querySelector('main h1'),
    );
    expect(fixture.service.create).toHaveBeenCalledOnce();
  },
);

test('background edit preserves footer focus and the next order focuses its heading', async () => {
  const update = fixture.service.update;
  let finish!: () => Promise<void>;
  fixture.service.update = vi.fn(
    (id: string, patch: ReviewPatch, signal: AbortSignal) =>
      new Promise<Review>((resolve) => {
        finish = async () => resolve(await update(id, patch, signal));
      }),
  );
  history.replaceState(null, '', `/account/reviews/${reviewId}/edit`);
  await render();
  await score('2');
  await click('Save changes');
  await route(`/trips/${bookingId}`);
  expect(host.textContent).toContain('Old order snapshot');
  const heading = host.querySelector('main .trips-panel h2');
  expect(document.activeElement).toBe(heading);
  const before = bookings.detail.mock.calls.length;
  const footer = host.querySelector<HTMLAnchorElement>('footer a')!;
  footer.focus();
  await act(async () => finish());
  expect(host.textContent).toContain('Fresh order snapshot');
  expect(bookings.detail.mock.calls.length).toBeGreaterThan(before);
  expect(host.querySelector('main .trips-panel h2')).toBe(heading);
  expect(document.activeElement).toBe(footer);
  expect(fixture.service.update).toHaveBeenCalledOnce();

  await route(`/trips/${eligibleBooking}`);
  const nextHeading = host.querySelector('main .trips-panel h2');
  expect(nextHeading).not.toBe(heading);
  expect(document.activeElement).toBe(nextHeading);
});

test.each(['list', 'detail', 'recent'] as const)(
  'a %s refusal closes private portal views until a new login',
  async (method) => {
    bookings[method].mockRejectedValue(new BookingReadError('unauthorized'));
    history.replaceState(
      null,
      '',
      method === 'detail' ? `/trips/${bookingId}` : '/trips',
    );
    await render();
    expect(host.textContent).not.toContain('Private synthetic stay');
    expect(location.pathname).toBe('/sign-in');
    expect(refused).toHaveBeenCalledOnce();
    await route('/account/reviews');
    expect(host.querySelector('.review-list')).toBeNull();
    bookings = bookingSource();
    await render('replacement');
    expect(location.pathname).toBe('/account/reviews');
    expect(host.querySelector('[data-review-open]')).toBeTruthy();
  },
);

test('Reviews refusal clears shared private state even if the session owner callback fails', async () => {
  refused.mockImplementation(() => {
    throw new Error('PRIVATE session owner detail');
  });
  fixture.service.get = vi.fn(async () => {
    throw new ReviewFailure('unauthorized');
  });
  history.replaceState(null, '', `/account/reviews/${reviewId}`);
  await render();
  expect(refused).toHaveBeenCalledOnce();
  expect(host.textContent).not.toContain('PRIVATE');
  expect(location.pathname).toBe('/sign-in');
  // Refreshing entitlement must not revive this rejected login.
  await render('first', true, '2099-01-01T00:00:00Z');
  await route('/inbox');
  expect(location.pathname + location.search).toBe(
    '/sign-in?returnTo=%2Finbox',
  );
  expect(refused).toHaveBeenCalledOnce();
  await route('/trips');
  expect(host.textContent).not.toContain('Private synthetic stay');
});

test('an old login read refusal cannot close the replacement login', async () => {
  let reject!: (error: Error) => void;
  bookings.detail.mockImplementation(
    () =>
      new Promise((_resolve, fail) => {
        reject = fail;
      }),
  );
  history.replaceState(null, '', `/trips/${bookingId}`);
  await render();
  bookings = bookingSource();
  await render('replacement');
  await act(async () => reject(new BookingReadError('unauthorized')));
  expect(refused).not.toHaveBeenCalled();
  expect(host.textContent).toContain('Private synthetic stay');
});
