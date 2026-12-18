import { expect, test } from 'vitest';
import { sampleReview } from '../../../examples/reviews/fixtures';
import { reconcileReviews } from './reviewChanges';
import type { ReviewReceipt } from './reviewChanges';
import type { Review } from './model';

function receipt(
  review: Review,
  action: 'created' | 'updated' = 'updated',
): ReviewReceipt {
  return {
    action,
    reviewId: review.reviewId,
    bookingId: review.bookingId,
    review,
  };
}
const known = (...receipts: ReviewReceipt[]) =>
  new Map(receipts.map((r) => [r.reviewId.toLowerCase(), r]));

test('reconciles an acknowledged edit over an older page without mutating server rows', () => {
  const update = {
    ...sampleReview,
    reviewId: sampleReview.reviewId.toUpperCase(),
    overall: 2,
    comment: 'Acknowledged',
  };
  expect(reconcileReviews([sampleReview], known(receipt(update)))).toEqual([
    update,
  ]);
  expect(sampleReview.overall).toBe(5);
});

test('keeps a demonstrably newer server edit at PostgreSQL microsecond precision', () => {
  const update = {
    ...sampleReview,
    overall: 2,
    updatedAt: '2027-01-12T20:00:00.000001Z',
  };
  const newer = {
    ...sampleReview,
    overall: 3,
    updatedAt: '2027-01-12T20:00:00.000002Z',
  };
  expect(reconcileReviews([newer], known(receipt(update)))).toEqual([newer]);
});

test('archive acknowledgement prevents an older page from resurrecting the review', () => {
  const other = {
    ...sampleReview,
    reviewId: 'e345d98b-b0ed-4a8f-bec0-000000000001',
  };
  expect(
    reconcileReviews(
      [sampleReview, other],
      known({
        action: 'archived',
        reviewId: sampleReview.reviewId.toUpperCase(),
        bookingId: sampleReview.bookingId,
      }),
    ),
  ).toEqual([other]);
});

test('inserts known owned receipts in keyset order without duplicating rows or changing the source page', () => {
  const older = {
    ...sampleReview,
    createdAt: '2027-01-12T20:00:00.000001Z',
    updatedAt: '2027-01-13T00:00:00Z',
  };
  const next = {
    ...sampleReview,
    reviewId: 'e345d98b-b0ed-4a8f-bec0-000000000002',
    createdAt: '2027-01-12T20:00:00.000002Z',
    updatedAt: '2027-01-13T00:00:00Z',
  };
  const newest = {
    ...sampleReview,
    reviewId: 'e345d98b-b0ed-4a8f-bec0-000000000003',
    createdAt: '2027-01-12T20:00:00.0000020+00:00',
    updatedAt: '2027-01-13T00:00:00Z',
  };
  const overlay = known(receipt(next, 'created'), receipt(newest, 'created'));
  expect(reconcileReviews([older], overlay)).toEqual([newest, next, older]);
  expect(reconcileReviews([newest, next, older], overlay)).toEqual([
    newest,
    next,
    older,
  ]);
});

test('keeps empty/no-fraction timestamps and earlier known rows in the correct UTC order', () => {
  const later = {
    ...sampleReview,
    createdAt: '2027-01-12T20:00:00.001Z',
    updatedAt: '2027-01-13T00:00:00Z',
  };
  const earlier = {
    ...sampleReview,
    reviewId: 'a345d98b-b0ed-4a8f-bec0-2ac6e27d0004',
    createdAt: '2027-01-12T21:00:00+01:00',
  };
  expect(reconcileReviews([later], known(receipt(earlier, 'created')))).toEqual(
    [later, earlier],
  );
  expect(
    reconcileReviews(
      [sampleReview],
      known({
        action: 'updated',
        bookingId: sampleReview.bookingId,
        reviewId: sampleReview.reviewId,
      }),
    ),
  ).toEqual([sampleReview]);
});
