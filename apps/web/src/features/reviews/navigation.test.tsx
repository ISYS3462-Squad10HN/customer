// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { App } from '../../app/App';
import { navigate } from '../../app/navigation';
import {
  createFixture,
  eligibleBooking,
  reviewId,
  sampleReview,
} from '../../../examples/reviews/fixtures';
import { reviewPages } from './pages';
import { ReviewsProvider } from './runtime';
import type { ReviewChange } from './runtime';
import { ReviewFailure } from './service';
import type { Review } from './model';

let host: HTMLDivElement;
let root: Root;
let fixture: ReturnType<typeof createFixture>;
let sessionKey: string;
let onUnauthorized: () => void;
let onReviewChanged:
  ((change: ReviewChange) => void | Promise<void>) | undefined;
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
            pages={reviewPages}
            session={{ status: 'signed-in', admin: false, premium: false }}
          />
        </ReviewsProvider>
      </StrictMode>,
    ),
  );
}
async function click(name: string) {
  const button = [...host.querySelectorAll('button')].find(
    (node) => node.textContent === name,
  )!;
  expect(button).toBeDefined();
  button.focus();
  await act(async () => button.click());
}
async function startEdit() {
  window.history.replaceState(null, '', `/account/reviews/${reviewId}/edit`);
  await render();
  const score = host.querySelector<HTMLSelectElement>('.review-form select')!;
  await act(async () => {
    score.value = '4';
    score.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await click('Save changes');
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

test.each([
  ['/account/reviews', 'My reviews'],
  [`/account/reviews/${reviewId}`, 'My review'],
  [`/account/reviews/${reviewId}/edit`, 'Edit your review'],
])(
  'read retry on %s keeps keyboard focus on the persistent heading',
  async (href, title) => {
    let unavailable = true;
    const list = fixture.service.list;
    const get = fixture.service.get;
    fixture.service.list = vi.fn(
      async (cursor: string | null, signal: AbortSignal) => {
        if (unavailable) throw new ReviewFailure('unavailable');
        return list(cursor, signal);
      },
    );
    fixture.service.get = vi.fn(async (id: string, signal: AbortSignal) => {
      if (unavailable) throw new ReviewFailure('unavailable');
      return get(id, signal);
    });
    window.history.replaceState(null, '', href);
    await render();
    unavailable = false;
    await click('Retry');
    const heading = host.querySelector('h1');
    expect(heading?.textContent).toBe(title);
    expect(document.activeElement).toBe(heading);
    expect(host.querySelector('[role=alert]')).toBeNull();
    expect(host.querySelectorAll('main')).toHaveLength(1);
    expect(host.querySelectorAll('footer')).toHaveLength(1);
  },
);

test('eligibility retry retains the draft and focus through checking and recovery', async () => {
  let unavailable = true;
  let finish!: (value: 'eligible') => void;
  fixture.eligibility = vi.fn(() => {
    if (unavailable) return Promise.reject(new ReviewFailure('unavailable'));
    return new Promise<'eligible'>((resolve) => (finish = resolve));
  });
  window.history.replaceState(null, '', `/trips/${eligibleBooking}/review`);
  await render();
  const comment = host.querySelector('textarea')!;
  await act(async () => {
    Object.getOwnPropertyDescriptor(
      HTMLTextAreaElement.prototype,
      'value',
    )!.set!.call(comment, 'Retained through eligibility retry');
    comment.dispatchEvent(new Event('input', { bubbles: true }));
  });
  unavailable = false;
  await click('Retry eligibility check');
  const status = document.activeElement;
  expect(status?.tagName).toBe('P');
  expect(status?.textContent).toContain('Checking current booking eligibility');
  await act(async () => finish('eligible'));
  expect(document.activeElement).toBe(status);
  expect(status?.isConnected).toBe(true);
  expect(comment.value).toBe('Retained through eligibility retry');
  expect(
    host.querySelector<HTMLButtonElement>('button[type=submit]')?.disabled,
  ).toBe(false);
});

test('a late same-login mutation refusal clears private views after leaving the editor', async () => {
  let reject!: (reason: ReviewFailure) => void;
  fixture.service.update = vi.fn(
    () => new Promise<Review>((_resolve, fail) => (reject = fail)),
  );
  await startEdit();
  expect(fixture.service.update).toHaveBeenCalledOnce();
  await act(async () => navigate('/account/reviews'));
  expect(host.querySelectorAll('[data-review-open]').length).toBeGreaterThan(0);
  await act(async () => reject(new ReviewFailure('unauthorized')));
  expect(onUnauthorized).toHaveBeenCalledOnce();
  expect(host.querySelectorAll('[data-review-open]')).toHaveLength(0);
  expect(host.textContent).toContain('Sign in again');
});

test('an old-login mutation refusal cannot sign out the replacement login', async () => {
  let reject!: (reason: ReviewFailure) => void;
  let oldSignal!: AbortSignal;
  fixture.service.update = vi.fn(
    (_id, _patch, signal) =>
      new Promise<Review>((_resolve, fail) => {
        reject = fail;
        oldSignal = signal;
      }),
  );
  await startEdit();
  fixture.account('b');
  sessionKey = 'synthetic-login-b';
  await render();
  expect(oldSignal.aborted).toBe(true);
  await act(async () => navigate('/account/reviews'));
  await act(async () => reject(new ReviewFailure('unauthorized')));
  expect(onUnauthorized).not.toHaveBeenCalled();
  expect(host.textContent).toContain('You have no active reviews');
  expect(host.textContent).not.toContain(sampleReview.comment);
});

test('an uncertain save keeps the draft keyboard-accessible while blocking another write', async () => {
  onReviewChanged = vi.fn();
  fixture.service.update = vi.fn(async () => {
    throw new ReviewFailure('uncertain');
  });
  await startEdit();
  const comment = host.querySelector('textarea')!;
  expect(comment.value).toBe(sampleReview.comment);
  expect(comment.matches(':disabled')).toBe(false);
  comment.focus();
  expect(document.activeElement).toBe(comment);
  expect(
    host.querySelector<HTMLButtonElement>('button[type=submit]')?.disabled,
  ).toBe(true);
  await act(async () =>
    host
      .querySelector('form')!
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })),
  );
  expect(fixture.service.update).toHaveBeenCalledOnce();
  expect(onReviewChanged).not.toHaveBeenCalled();
  expect(host.textContent).toContain('no automatic retry');
});

test('acknowledged edits notify related views with only the owned CP identifiers', async () => {
  onReviewChanged = vi.fn();
  await startEdit();
  expect(onReviewChanged).toHaveBeenCalledExactlyOnceWith({
    action: 'updated',
    bookingId: sampleReview.bookingId,
    reviewId,
  });
  expect(location.pathname).toBe(`/account/reviews/${reviewId}`);
});

test('a committed save after leaving the editor invalidates related views without late navigation', async () => {
  let finish!: (review: Review) => void;
  onReviewChanged = vi.fn();
  fixture.service.update = vi.fn(
    () =>
      new Promise<Review>((resolve) => {
        finish = resolve;
      }),
  );
  await startEdit();
  await act(async () => navigate('/account'));
  await act(async () => finish({ ...sampleReview, overall: 4 }));
  expect(onReviewChanged).toHaveBeenCalledExactlyOnceWith({
    action: 'updated',
    bookingId: sampleReview.bookingId,
    reviewId,
  });
  expect(location.pathname).toBe('/account');
});

test('old-login completion cannot notify the replacement login', async () => {
  let finish!: (review: Review) => void;
  onReviewChanged = vi.fn();
  fixture.service.update = vi.fn(
    () =>
      new Promise<Review>((resolve) => {
        finish = resolve;
      }),
  );
  await startEdit();
  fixture.account('b');
  sessionKey = 'synthetic-login-b';
  await render();
  await act(async () => finish({ ...sampleReview, overall: 4 }));
  expect(onReviewChanged).not.toHaveBeenCalled();
  expect(host.textContent).not.toContain(sampleReview.comment);
});

test.each(['sync', 'async'])(
  'a %s consumer refresh failure preserves a confirmed save and exposes safe recovery guidance',
  async (mode) => {
    onReviewChanged = vi.fn(() => {
      if (mode === 'async')
        return Promise.reject(new Error('PRIVATE consumer failure'));
      throw new Error('PRIVATE consumer failure');
    });
    fixture.service.update = vi.fn(fixture.service.update);
    await startEdit();
    expect(location.pathname).toBe(`/account/reviews/${reviewId}`);
    expect(fixture.service.update).toHaveBeenCalledOnce();
    await act(async () => navigate('/account/reviews'));
    expect(host.textContent).toContain('Review updated. Refresh related views');
    expect(host.textContent).not.toContain('PRIVATE consumer failure');
  },
);
