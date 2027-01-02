import { renderToStaticMarkup } from 'react-dom/server';
import type { ReactNode } from 'react';
import { beforeEach, expect, test, vi } from 'vitest';
import { PortalLayout } from '../../app/App';
import { matchPortalRoute } from '../../app/routes';
import {
  bookingId,
  createFixture,
  feedbackOptions,
  reviewId,
  sampleReview,
} from '../../../examples/reviews/fixtures';
import {
  ArchiveReview,
  ReviewBody,
  ReviewEntryLink,
  ReviewError,
  ReviewForm,
  ReviewLink,
} from './components';
import { reviewPages, reviewRoute, ReviewsRoute } from './pages';
import {
  ReviewMutations,
  useMutationState,
  useReviewRead,
  useReviews,
} from './runtime';
import type { FailureKind } from './service';
import { ReviewChanges } from './reviewChanges';

vi.mock('./runtime', async (original) => ({
  ...(await original<typeof import('./runtime')>()),
  useReviews: vi.fn(),
  useReviewRead: vi.fn(),
  useMutationState: vi.fn(),
}));
const navigate = vi.fn();
const retry = vi.fn();
const f = createFixture();
const runtime = {
  service: f.service,
  eligibility: f.eligibility,
  sessionKey: 'synthetic-login',
  mutations: new ReviewMutations(),
  changes: new ReviewChanges(),
  publishChange: vi.fn(),
  refused: false,
  refuse: vi.fn(),
  notice: '',
  announce: vi.fn(),
};
const render = (node: ReactNode) => renderToStaticMarkup(node);
beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(useReviews).mockReturnValue({ ...runtime });
  vi.mocked(useReviewRead).mockReturnValue({ loading: true, retry });
  vi.mocked(useMutationState).mockReturnValue(undefined);
});

test('review entry and return links use canonical CP UUIDs compatible with Trips owned reads', () => {
  const upper = bookingId.toUpperCase();
  expect(
    render(<ReviewEntryLink bookingId={upper} eligibility="eligible" />),
  ).toContain(`href="/trips/${bookingId}/review"`);
  expect(
    render(
      <ReviewEntryLink
        bookingId={upper}
        reviewId={reviewId.toUpperCase()}
        eligibility="ineligible"
      />,
    ),
  ).toContain(`href="/account/reviews/${reviewId}"`);
  expect(
    render(
      <ReviewForm
        bookingId={upper}
        options={feedbackOptions}
        eligibility="eligible"
        retryEligibility={retry}
        navigate={navigate}
      />,
    ),
  ).toContain(`href="/trips/${bookingId}"`);
});

test('shared shell mounts Account reviews and protects create/detail/edit behind the session boundary', () => {
  const href = '/account/reviews';
  const markup = render(
    <PortalLayout
      href={href}
      route={matchPortalRoute(href)}
      session={{ status: 'signed-in', admin: false, premium: false }}
      pages={reviewPages}
    />,
  );
  expect(markup).toContain('My reviews');
  expect(markup).toContain('href="/account" aria-current="location"');
  expect(markup.match(/<main/g)).toHaveLength(1);
  const protectedPath = `/trips/${bookingId}/review?source=trip#editor`;
  const denied = render(
    <PortalLayout
      href={protectedPath}
      route={matchPortalRoute(protectedPath.split('?')[0]!)}
      session={{ status: 'signed-out' }}
      pages={reviewPages}
    />,
  );
  expect(denied).toContain('returnTo=');
  expect(denied).not.toContain('Publish review');
});
test.each(['/account/reviews', '/account/reviews/'])(
  'resolves owned list %s',
  (href) => expect(reviewRoute(href)).toEqual({ mode: 'list' }),
);
test.each([
  `/account/reviews/${reviewId}`,
  `/account/reviews/${reviewId}/edit`,
  `/trips/${bookingId}/review`,
])('resolves only pinned review route IDs: %s', (href) =>
  expect(reviewRoute(href + '?source=owned#editor')?.id).toBe(
    href.includes('/trips') ? bookingId : reviewId,
  ),
);
test.each([
  '//external.invalid/account/reviews',
  '/account/reviews/not-an-id',
  '/account/reviews/' + reviewId + '/other',
  '/trips/not-a-booking/review',
  '/trips/' + bookingId + '/review/extra',
  '/account/profile',
])('rejects invalid route %s', (href) => {
  expect(reviewRoute(href)).toBeUndefined();
  expect(render(<ReviewsRoute href={href} navigate={navigate} />)).toContain(
    'Review link unavailable',
  );
});
test('session refusal removes the editor and supplies an allowed sign-in return', () => {
  vi.mocked(useReviews).mockReturnValue({ ...runtime, refused: true });
  const markup = render(
    <ReviewsRoute href={`/trips/${bookingId}/review`} navigate={navigate} />,
  );
  expect(markup).toContain('Sign in again');
  expect(markup).not.toContain('Loading review editor');
  expect(markup).toContain('returnTo=');
});
test.each([
  'unauthorized',
  'not-found',
  'validation',
  'conflict',
  'unavailable',
  'invalid',
  'uncertain',
] as FailureKind[])(
  'renders safe %s messages and exposes retry only on read failures',
  (kind) => {
    const markup = render(<ReviewError kind={kind} retry={retry} />);
    expect(markup).toContain('role="alert"');
    expect(markup.includes('>Retry</button>')).toBe(
      ['unavailable', 'invalid'].includes(kind),
    );
  },
);
test('trusted eligibility links do not infer permission from date, payment or missing review ID', () => {
  expect(
    render(<ReviewEntryLink bookingId={bookingId} eligibility="eligible" />),
  ).toContain(`/trips/${bookingId}/review`);
  expect(
    render(<ReviewEntryLink bookingId={bookingId} eligibility="ineligible" />),
  ).toContain('not eligible');
  expect(
    render(<ReviewEntryLink bookingId={bookingId} eligibility="unavailable" />),
  ).toContain('could not be checked');
  expect(
    render(
      <ReviewEntryLink
        bookingId={bookingId}
        eligibility="ineligible"
        reviewId={reviewId}
      />,
    ),
  ).toContain(`/account/reviews/${reviewId}`);
  expect(
    render(<ReviewEntryLink bookingId="bad" eligibility="eligible" />),
  ).toBe('');
  expect(
    render(<ReviewLink href="/account/reviews">My reviews</ReviewLink>),
  ).toContain('href="/account/reviews"');
});
test('list distinguishes empty, unavailable and incomplete reads; long excerpts remain escaped', () => {
  vi.mocked(useReviewRead).mockReturnValue({
    loading: false,
    value: { items: [], nextCursor: null },
    retry,
  });
  expect(
    render(<ReviewsRoute href="/account/reviews" navigate={navigate} />),
  ).toContain('no active reviews');
  vi.mocked(useReviewRead).mockReturnValue({
    loading: false,
    error: 'unavailable',
    retry,
  });
  let markup = render(
    <ReviewsRoute href="/account/reviews" navigate={navigate} />,
  );
  expect(markup).toContain('temporarily unavailable');
  expect(markup).not.toContain('no active reviews');
  vi.mocked(useReviews).mockReturnValue({
    ...runtime,
    notice: 'Review published.',
  });
  vi.mocked(useReviewRead).mockReturnValue({
    loading: false,
    value: {
      items: [{ ...sampleReview, comment: '<script>' + 'x'.repeat(260) }],
      nextCursor: 'next',
    },
    retry,
  });
  markup = render(<ReviewsRoute href="/account/reviews" navigate={navigate} />);
  expect(markup).toContain('Load more reviews');
  expect(markup).toContain('Review published.');
  expect(markup).not.toContain('<script>');
  expect(markup).toContain('…');
  vi.mocked(useReviewRead).mockReturnValue({
    loading: false,
    value: { items: [{ ...sampleReview, comment: null }], nextCursor: null },
    retry,
  });
  expect(
    render(<ReviewsRoute href="/account/reviews" navigate={navigate} />),
  ).toContain('All reviews loaded');
});
test('owned detail uses typed review and catalogue data, rather than raw server HTML or raw feedback codes', () => {
  vi.mocked(useReviewRead)
    .mockReturnValueOnce({ loading: false, value: sampleReview, retry })
    .mockReturnValueOnce({ loading: false, value: feedbackOptions, retry });
  const markup = render(
    <ReviewsRoute href={`/account/reviews/${reviewId}`} navigate={navigate} />,
  );
  expect(markup).toContain('Overall: 5/5');
  expect(markup).toContain('Edit review');
  expect(markup).toContain('The food is delicious');
  expect(markup).not.toContain('SERVICE_FOOD_DELICIOUS');
  expect(markup).toContain('Remove this review?');
  expect(
    render(
      <ReviewBody
        review={{
          ...sampleReview,
          subratings: {},
          feedback: { room: ['unknown'] },
          comment: null,
        }}
        options={feedbackOptions}
      />,
    ),
  ).toContain('Feedback option unavailable');
});
test('detail and editor show retryable read failures without an invented empty review', () => {
  vi.mocked(useReviewRead).mockReturnValue({
    loading: false,
    error: 'not-found',
    retry,
  });
  for (const href of [
    `/account/reviews/${reviewId}`,
    `/account/reviews/${reviewId}/edit`,
  ]) {
    const markup = render(<ReviewsRoute href={href} navigate={navigate} />);
    expect(markup).toContain('not available to your account');
    expect(markup).not.toContain('Publish review');
  }
});
test.each(['checking', 'eligible', 'ineligible', 'unavailable'] as const)(
  'the %s creation gate preserves fields and only eligible permits publish',
  (eligibility) => {
    const markup = render(
      <ReviewForm
        bookingId={bookingId}
        options={feedbackOptions}
        eligibility={eligibility}
        retryEligibility={retry}
        navigate={navigate}
      />,
    );
    expect(markup).toContain('Overall score');
    expect(markup).toContain('Comment (optional)');
    expect(markup).toContain('Overall is your own rating');
    expect(markup.match(/<input/g)).toBeNull();
    if (eligibility === 'unavailable')
      expect(markup).toContain('Retry eligibility check');
    expect(markup.includes('type="submit" disabled=""')).toBe(
      eligibility !== 'eligible',
    );
  },
);
test('saved category scores cannot be silently nulled by an edit', () => {
  const markup = render(
    <ReviewForm
      bookingId={bookingId}
      original={sampleReview}
      options={feedbackOptions}
      eligibility="eligible"
      retryEligibility={retry}
      navigate={navigate}
    />,
  );
  expect(markup).toContain('value="" disabled=""');
  expect(markup).toContain('The room was spotless');
  expect(markup).toContain('Save changes');
});
test.each(['pending', 'uncertain'] as const)(
  'pending/ambiguous mutations block duplicate actions: %s',
  (state) => {
    vi.mocked(useMutationState).mockReturnValue(state);
    const form = render(
      <ReviewForm
        bookingId={bookingId}
        options={feedbackOptions}
        eligibility="eligible"
        retryEligibility={retry}
        navigate={navigate}
      />,
    );
    expect(form.includes('<fieldset disabled=""')).toBe(state === 'pending');
    expect(form).toContain('type="submit" disabled=""');
    expect(form).toContain(
      state === 'pending' ? 'Saving…' : 'We could not confirm',
    );
    const archive = render(
      <ArchiveReview review={sampleReview} navigate={navigate} />,
    );
    expect(archive).toContain('type="button" disabled=""');
  },
);
test('editor loads content then the trusted eligibility port, and owned edits need no new booking authorization', () => {
  vi.mocked(useReviewRead)
    .mockReturnValueOnce({
      loading: false,
      value: { options: feedbackOptions, original: undefined },
      retry,
    })
    .mockReturnValue({ loading: false, value: 'eligible', retry });
  expect(
    render(
      <ReviewsRoute href={`/trips/${bookingId}/review`} navigate={navigate} />,
    ),
  ).toContain('Publish review');
  vi.mocked(useReviewRead)
    .mockReturnValueOnce({
      loading: false,
      value: { options: feedbackOptions, original: sampleReview },
      retry,
    })
    .mockReturnValue({ loading: false, error: 'unavailable', retry });
  expect(
    render(
      <ReviewsRoute
        href={`/account/reviews/${reviewId}/edit`}
        navigate={navigate}
      />,
    ),
  ).toContain('Retry eligibility check');
});
