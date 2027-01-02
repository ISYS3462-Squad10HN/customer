// @vitest-environment jsdom
import { act, StrictMode, useEffect } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { App } from '../../app/App';
import type { PortalPageProps } from '../../app/App';
import {
  createFixture,
  eligibleBooking,
  sampleReview,
} from '../../../examples/reviews/fixtures';
import { reviewPages, ReviewsRoute } from './pages';
import { ReviewsProvider, useReviews } from './runtime';
import type { ReviewChange } from './runtime';

let host: HTMLDivElement;
let root: Root;
let fixture: ReturnType<typeof createFixture>;
let sessionKey: string;
let onUnauthorized: () => void;
let onReviewChanged:
  ((change: ReviewChange) => void | Promise<void>) | undefined;
let binding: ReturnType<typeof useReviews>;
function ObservedList(props: PortalPageProps) {
  const runtime = useReviews();
  useEffect(() => {
    binding = runtime;
  }, [runtime]);
  return <ReviewsRoute {...props} />;
}
const pages = { ...reviewPages, reviews: ObservedList };
async function render() {
  await act(async () =>
    root.render(
      <StrictMode>
        <ReviewsProvider
          service={fixture.service}
          eligibility={fixture.eligibility}
          sessionKey={sessionKey}
          onUnauthorized={onUnauthorized}
          onReviewChanged={onReviewChanged}
        >
          <App
            pages={pages}
            session={{ status: 'signed-in', admin: false, premium: false }}
          />
        </ReviewsProvider>
      </StrictMode>,
    ),
  );
}
beforeEach(() => {
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  fixture = createFixture();
  sessionKey = 'synthetic-login-a';
  onUnauthorized = vi.fn();
  onReviewChanged = undefined;
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  window.history.replaceState(null, '', '/account/reviews');
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});
async function show(path: string) {
  window.history.replaceState(null, '', path);
  await render();
}
const offline = () =>
  vi.spyOn(window.navigator, 'onLine', 'get').mockReturnValue(false);

test('shows a skeleton while reviews load', async () => {
  fixture.service.list = vi.fn(() => new Promise<never>(() => {}));
  await show('/account/reviews');
  // The label is in the status before the busy rows.
  expect(
    host.querySelector('.rs-skeleton')?.previousElementSibling?.textContent,
  ).toContain('Loading reviews');
});

test('offers the way to write a first review', async () => {
  fixture.service.list = vi.fn(async () => ({ items: [], nextCursor: null }));
  await show('/account/reviews');
  expect(host.querySelector('.rs-state--empty a')?.getAttribute('href')).toBe(
    '/trips',
  );
});

test('says when the device is offline', async () => {
  offline();
  await show('/account/reviews');
  expect(host.querySelector('.rs-state--offline')).not.toBeNull();
});

test('disables publishing offline and says why', async () => {
  offline();
  await show(`/trips/${eligibleBooking}/review`);
  expect(
    host.querySelector<HTMLButtonElement>('button[type=submit]')?.disabled,
  ).toBe(true);
  expect(host.textContent).toContain('Reconnect to publish your review.');
});

test('an archived review slides out before the list drops it', async () => {
  await show('/account/reviews');
  const row = host.querySelector<HTMLElement>('[data-review-row]')!;
  await act(async () => {
    await binding.publishChange({
      action: 'archived',
      bookingId: sampleReview.bookingId,
      reviewId: row.dataset.reviewRow!,
    });
  });
  expect(row.classList.contains('rs-leaving')).toBe(true);
  expect(row.isConnected).toBe(true);
  await act(async () => {
    row.dispatchEvent(new Event('animationend'));
  });
  expect(row.isConnected).toBe(false);
});
