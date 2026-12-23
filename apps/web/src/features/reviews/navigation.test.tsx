// @vitest-environment jsdom
import { act, StrictMode, useEffect } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { App } from '../../app/App';
import type { PortalPageProps } from '../../app/App';
import { navigate } from '../../app/navigation';
import {
  createFixture,
  eligibleBooking,
  reviewId,
  sampleReview,
} from '../../../examples/reviews/fixtures';
import { reviewPages, ReviewsRoute } from './pages';
import { ReviewsProvider, useReviews } from './runtime';
import type { ReviewChange } from './runtime';
import { ReviewFailure } from './service';
import type { Review } from './model';
import type { ReviewPage } from './service';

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

test('standalone refusal closes pending writes and ignores a throwing owner callback', async () => {
  onUnauthorized = vi.fn(() => {
    throw new Error('Synthetic owner failure');
  });
  onReviewChanged = vi.fn();
  fixture.holdNextWrite();
  await startEdit();
  fixture.scenario('unauthorized');
  await act(async () => navigate('/account/reviews'));
  expect(host.querySelector('.review-form')).toBeNull();
  expect(host.querySelector('.review-list')).toBeNull();
  expect(onUnauthorized).toHaveBeenCalledOnce();
  await act(async () => fixture.releaseWrite());
  expect(onReviewChanged).not.toHaveBeenCalled();
  expect(host.textContent).not.toContain('Review updated.');
  await act(async () => navigate(`/account/reviews/${reviewId}`));
  expect(onUnauthorized).toHaveBeenCalledOnce();
  expect(host.querySelector('.review-content')).toBeNull();
});

test('early creation shows the trusted date, retains draft and focus, and needs an explicit eligibility recheck', async () => {
  window.history.replaceState(null, '', `/trips/${eligibleBooking}/review`);
  fixture.scenario('too-early');
  const eligibility = vi.fn(fixture.eligibility);
  fixture.eligibility = eligibility;
  await render();
  const field = host.querySelector<HTMLSelectElement>('.review-form select')!;
  const comment = host.querySelector<HTMLTextAreaElement>('textarea')!;
  await act(async () => {
    field.value = '4';
    field.dispatchEvent(new Event('change', { bubbles: true }));
    // React's value tracker needs the native setter to model an actual input event.
    Object.getOwnPropertyDescriptor(
      HTMLTextAreaElement.prototype,
      'value',
    )!.set!.call(comment, 'Keep this draft');
    comment.dispatchEvent(new Event('input', { bubbles: true }));
  });
  const reads = eligibility.mock.calls.length;
  await click('Publish review');
  expect(host.querySelector<HTMLTimeElement>('main time')?.dateTime).toBe(
    '2027-01-12',
  );
  expect(host.textContent).toContain('It is too early to review');
  expect(comment.value).toBe('Keep this draft');
  expect(field.value).toBe('4');
  expect(host.querySelector<HTMLButtonElement>('[type=submit]')!.disabled).toBe(
    true,
  );
  expect(fixture.calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  expect(eligibility).toHaveBeenCalledTimes(reads);
  fixture.scenario('ineligible');
  await click('Check review eligibility');
  expect(host.textContent).toContain('This stay is not eligible');
  expect(comment.value).toBe('Keep this draft');
  expect(host.querySelector<HTMLButtonElement>('[type=submit]')!.disabled).toBe(
    true,
  );
  expect(document.activeElement?.textContent).toContain(
    'This stay is not eligible',
  );
  fixture.scenario('normal');
  await click('Check review eligibility');
  expect(host.querySelector<HTMLTimeElement>('main time')).toBeNull();
  expect(comment.value).toBe('Keep this draft');
  expect(host.querySelector<HTMLButtonElement>('[type=submit]')!.disabled).toBe(
    false,
  );
  expect(fixture.calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  await click('Publish review');
  expect(host.querySelector('h1')?.textContent).toBe('My review');
  expect(host.textContent).toContain('Keep this draft');
  expect(fixture.calls.filter((c) => c.method === 'POST')).toHaveLength(2);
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

test.each(['detail', 'edit'])(
  'a held save reconciles a reopened %s without another write or focus change',
  async (view) => {
    let finish!: (review: Review) => void;
    fixture.service.update = vi.fn(
      () =>
        new Promise<Review>((resolve) => {
          finish = resolve;
        }),
    );
    await startEdit();
    await act(async () => navigate('/account/reviews'));
    await act(async () =>
      navigate(`/account/reviews/${reviewId}${view === 'edit' ? '/edit' : ''}`),
    );
    const focused = host.querySelector<HTMLAnchorElement>(
      'a[href="/account/reviews"]',
    )!;
    focused.focus();
    await act(async () =>
      finish({
        ...sampleReview,
        overall: 2,
        comment: 'Acknowledged detail and editor',
        reviewId: reviewId.toUpperCase(),
      }),
    );
    if (view === 'edit') {
      expect(host.querySelector('select')?.value).toBe('2');
      expect(host.querySelector('textarea')?.value).toBe(
        'Acknowledged detail and editor',
      );
      expect(
        host.querySelector<HTMLButtonElement>('button[type=submit]')?.disabled,
      ).toBe(false);
    } else {
      expect(host.textContent).toContain('Overall: 2/5');
      expect(host.textContent).toContain('Acknowledged detail and editor');
    }
    expect(document.activeElement).toBe(focused);
    expect(location.pathname).toBe(
      `/account/reviews/${reviewId}${view === 'edit' ? '/edit' : ''}`,
    );
    expect(fixture.service.update).toHaveBeenCalledOnce();
  },
);

test.each(['detail', 'edit'])(
  'an older held read cannot undo a save receipt on %s',
  async (view) => {
    let finish!: (review: Review) => void;
    let read!: (review: Review) => void;
    fixture.service.update = vi.fn(
      () =>
        new Promise<Review>((resolve) => {
          finish = resolve;
        }),
    );
    await startEdit();
    await act(async () => navigate('/account/reviews'));
    fixture.service.get = vi.fn(
      () =>
        new Promise<Review>((resolve) => {
          read = resolve;
        }),
    );
    await act(async () =>
      navigate(`/account/reviews/${reviewId}${view === 'edit' ? '/edit' : ''}`),
    );
    await act(async () =>
      finish({
        ...sampleReview,
        overall: 2,
        comment: 'Receipt beats detail read',
      }),
    );
    await act(async () => read(sampleReview));
    if (view === 'edit') {
      expect(host.querySelector('select')?.value).toBe('2');
      expect(host.querySelector('textarea')?.value).toBe(
        'Receipt beats detail read',
      );
    } else expect(host.textContent).toContain('Overall: 2/5');
    expect(fixture.service.update).toHaveBeenCalledOnce();
  },
);

test('a mounted editor preserves local input and focus while adopting untouched acknowledged fields', async () => {
  vi.spyOn(fixture.service, 'update');
  await render();
  await act(async () => navigate(`/account/reviews/${reviewId}/edit`));
  const comment = host.querySelector('textarea')!;
  const setter = Object.getOwnPropertyDescriptor(
    HTMLTextAreaElement.prototype,
    'value',
  )!.set!;
  await act(async () => {
    setter.call(comment, 'My unsaved draft');
    comment.dispatchEvent(new Event('input', { bubbles: true }));
  });
  comment.focus();
  await act(async () =>
    binding.publishChange(
      { action: 'updated', bookingId: sampleReview.bookingId, reviewId },
      { ...sampleReview, overall: 2, comment: 'Other acknowledged comment' },
    ),
  );
  expect(host.querySelector('select')?.value).toBe('2');
  expect(comment.value).toBe('My unsaved draft');
  expect(document.activeElement).toBe(comment);
  await click('Save changes');
  expect(fixture.service.update).toHaveBeenCalledWith(
    reviewId,
    { comment: 'My unsaved draft' },
    expect.any(AbortSignal),
  );
});

test.each(['detail', 'edit'])(
  'an acknowledged archive removes stale active controls on %s',
  async (view) => {
    await render();
    await act(async () =>
      navigate(`/account/reviews/${reviewId}${view === 'edit' ? '/edit' : ''}`),
    );
    const removedControl = host.querySelector<HTMLAnchorElement>(
      view === 'edit' ? '.review-form a' : '.review-actions a',
    )!;
    removedControl.focus();
    await act(async () =>
      binding.publishChange({
        action: 'archived',
        bookingId: sampleReview.bookingId,
        reviewId,
      }),
    );
    expect(host.textContent).toContain('Review removed from active reviews.');
    expect(host.querySelector('form')).toBeNull();
    expect(host.textContent).not.toContain('Remove review');
    expect(host.textContent).not.toContain(sampleReview.comment);
    expect(document.activeElement).toBe(host.querySelector('h1'));
    expect(
      host.querySelector('.reviews-page a[href="/account/reviews"]'),
    ).not.toBeNull();
  },
);

test.each(['detail', 'edit'])(
  'an archive on %s preserves focus on a retained portal control',
  async (view) => {
    await render();
    await act(async () =>
      navigate(`/account/reviews/${reviewId}${view === 'edit' ? '/edit' : ''}`),
    );
    const retained = host.querySelector<HTMLAnchorElement>('footer a')!;
    retained.focus();
    await act(async () =>
      binding.publishChange({
        action: 'archived',
        bookingId: sampleReview.bookingId,
        reviewId,
      }),
    );
    expect(host.textContent).toContain('Review removed from active reviews.');
    expect(document.activeElement).toBe(retained);
  },
);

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

test('a save finishing on My reviews reconciles its card without changing route, focus or issuing another write', async () => {
  let finish!: (review: Review) => void;
  fixture.service.update = vi.fn(
    () =>
      new Promise<Review>((resolve) => {
        finish = resolve;
      }),
  );
  await startEdit();
  await act(async () => navigate('/account/reviews'));
  const link = host.querySelector<HTMLAnchorElement>(
    `a[href="/account/reviews/${reviewId}"]`,
  )!;
  link.focus();
  await act(async () =>
    finish({
      ...sampleReview,
      overall: 2,
      comment: 'Acknowledged new comment',
      reviewId: reviewId.toUpperCase(),
    }),
  );
  expect(link.closest('li')?.textContent).toContain('Overall: 2/5');
  expect(link.closest('li')?.textContent).toContain('Acknowledged new comment');
  expect(location.pathname).toBe('/account/reviews');
  expect(document.activeElement).toBe(link);
  expect(fixture.service.update).toHaveBeenCalledOnce();
  fixture.account('b');
  sessionKey = 'synthetic-login-b';
  await render();
  expect(host.textContent).not.toContain('Acknowledged new comment');
});

test('an acknowledged create appears on an already-loaded empty list without a second write or focus change', async () => {
  let finish!: (review: Review) => void;
  fixture.service.create = vi.fn(
    () =>
      new Promise<Review>((resolve) => {
        finish = resolve;
      }),
  );
  window.history.replaceState(null, '', `/trips/${eligibleBooking}/review`);
  await render();
  const score = host.querySelector<HTMLSelectElement>('.review-form select')!;
  await act(async () => {
    score.value = '5';
    score.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await click('Publish review');
  fixture.scenario('empty');
  await act(async () => navigate('/account/reviews'));
  const refresh = host.querySelector<HTMLButtonElement>('button')!;
  refresh.focus();
  await act(async () =>
    finish({
      ...sampleReview,
      bookingId: eligibleBooking,
      comment: 'Late create receipt',
    }),
  );
  expect(host.textContent).toContain('Late create receipt');
  expect(host.textContent).not.toContain('You have no active reviews');
  expect(document.activeElement).toBe(refresh);
  expect(location.pathname).toBe('/account/reviews');
  expect(fixture.service.create).toHaveBeenCalledOnce();
});

test('archiving the last loaded row preserves access to a continuation page and safe focus', async () => {
  vi.stubGlobal('matchMedia', () => ({ matches: true }));
  const next = { ...sampleReview, reviewId: eligibleBooking };
  fixture.service.list = vi.fn(async (cursor) =>
    cursor === null
      ? { items: [sampleReview], nextCursor: 'two' }
      : { items: [next], nextCursor: null },
  );
  await render();
  host.querySelector<HTMLAnchorElement>('[data-review-open]')!.focus();
  await act(async () =>
    binding.publishChange({
      action: 'archived',
      bookingId: sampleReview.bookingId,
      reviewId,
    }),
  );
  expect(host.textContent).not.toContain('You have no active reviews');
  expect(document.activeElement).toBe(host.querySelector('h1'));
  await click('Load more reviews');
  expect(host.querySelectorAll('[data-review-open]')).toHaveLength(1);
  expect(document.activeElement?.getAttribute('href')).toBe(
    `/account/reviews/${eligibleBooking}`,
  );
  expect(fixture.service.list).toHaveBeenLastCalledWith(
    'two',
    expect.any(AbortSignal),
  );
});

test('a list reply started before an acknowledged edit cannot restore the old score and comment', async () => {
  let finish!: (review: Review) => void;
  let finishList!: (page: ReviewPage) => void;
  fixture.service.update = vi.fn(
    () =>
      new Promise<Review>((resolve) => {
        finish = resolve;
      }),
  );
  await startEdit();
  fixture.service.list = vi.fn(
    () =>
      new Promise<ReviewPage>((resolve) => {
        finishList = resolve;
      }),
  );
  await act(async () => navigate('/account/reviews'));
  const refresh = host.querySelector<HTMLButtonElement>('button')!;
  refresh.focus();
  await act(async () =>
    finish({
      ...sampleReview,
      overall: 2,
      comment: 'Receipt beats older read',
    }),
  );
  await act(async () =>
    finishList({ items: [sampleReview], nextCursor: null }),
  );
  expect(host.querySelector('.review-list')?.textContent).toContain(
    'Overall: 2/5',
  );
  expect(host.querySelector('.review-list')?.textContent).toContain(
    'Receipt beats older read',
  );
  expect(document.activeElement).toBe(refresh);
  expect(fixture.service.update).toHaveBeenCalledOnce();
});

test('an explicit refresh can replace the local receipt with a later authoritative edit', async () => {
  let finish!: (review: Review) => void;
  fixture.service.update = vi.fn(
    () =>
      new Promise<Review>((resolve) => {
        finish = resolve;
      }),
  );
  await startEdit();
  await act(async () => navigate('/account/reviews'));
  await act(async () =>
    finish({ ...sampleReview, overall: 2, comment: 'Local receipt' }),
  );
  expect(host.textContent).toContain('Local receipt');
  fixture.rows.set(reviewId, {
    ...sampleReview,
    overall: 3,
    comment: 'Later server edit',
  });
  await click('Refresh reviews');
  expect(host.textContent).toContain('Later server edit');
  expect(host.textContent).not.toContain('Local receipt');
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

test('the proposed contract preserves a 1,000-word review through create, read and edit', async () => {
  fixture = createFixture('words-only');
  const long = Array(1000).fill('accommodation').join(' ');
  expect(long).toHaveLength(13999);
  const tooMany = Array(1001).fill('a').join(' ');
  const edit = long.replace('accommodation ', 'excellent\u00a0');
  async function enterComment(value: string) {
    const comment = host.querySelector<HTMLTextAreaElement>('textarea')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(
        HTMLTextAreaElement.prototype,
        'value',
      )!.set!.call(comment, value);
      comment.dispatchEvent(new Event('input', { bubbles: true }));
    });
  }
  window.history.replaceState(null, '', `/trips/${eligibleBooking}/review`);
  await render();
  const score = host.querySelector<HTMLSelectElement>('.review-form select')!;
  await act(async () => {
    score.value = '4';
    score.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await enterComment(tooMany);
  await click('Publish review');
  expect(host.textContent).toContain('Use at most 1,000 words.');
  expect(host.querySelector('textarea')!.value).toBe(tooMany);
  expect(fixture.calls.filter((call) => call.method === 'POST')).toHaveLength(
    0,
  );
  await enterComment(long);
  await click('Publish review');
  expect(host.querySelector('h1')?.textContent).toBe('My review');
  expect(host.textContent).toContain(long);
  const detail = location.pathname;
  await act(async () => navigate(`${detail}/edit`));
  expect(host.querySelector('textarea')!.value).toBe(long);
  await enterComment(tooMany);
  await click('Save changes');
  expect(host.querySelector('textarea')!.value).toBe(tooMany);
  expect(fixture.calls.filter((call) => call.method === 'PATCH')).toHaveLength(
    0,
  );
  await enterComment(edit);
  await click('Save changes');
  expect(location.pathname).toBe(detail);
  expect(host.textContent).toContain(edit);
  expect(fixture.calls.filter((call) => call.method === 'POST')).toHaveLength(
    1,
  );
  expect(
    fixture.calls
      .filter((call) => call.method === 'PATCH')
      .map((call) => call.body),
  ).toEqual([{ comment: edit }]);
  const saved = [...fixture.rows.values()].find(
    (review) => review.bookingId === eligibleBooking,
  );
  expect(saved?.comment).toBe(edit);
});
