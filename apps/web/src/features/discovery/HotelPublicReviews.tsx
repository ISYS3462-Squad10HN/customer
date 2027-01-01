import { useEffect, useRef } from 'react';
import {
  useHotelReviewPages,
  type HotelPublicReview,
  type HotelReviewClient,
  type HotelReviewScope,
} from './hotelReviews';

export type { HotelReviewClient } from './hotelReviews';

const dateLabel = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium',
  timeZone: 'UTC',
});
const categories = {
  SERVICE: 'Service',
  FRIENDLINESS: 'Friendliness',
  ROOM: 'Room',
};

function ReviewCard({ review }: { review: HotelPublicReview }) {
  return (
    <li className="hotel-review">
      <p>
        <strong>{review.reviewerName}</strong>{' '}
        <time dateTime={review.createdAt}>
          {dateLabel.format(new Date(review.createdAt))}
        </time>
      </p>
      <p>
        <strong>Overall: {review.overall} out of 5</strong>
      </p>
      {review.subcategoryScores && (
        <ul className="hotel-review__attributes" aria-label="Category ratings">
          {Object.entries(review.subcategoryScores).map(([category, value]) => (
            <li key={category}>
              {categories[category as keyof typeof categories]}: {value} out of
              5
            </li>
          ))}
        </ul>
      )}
      {review.presetFeedback.length > 0 && (
        <ul className="hotel-review__attributes" aria-label="Selected feedback">
          {review.presetFeedback.map(({ subcategory, label }, index) => (
            <li key={index}>
              {categories[subcategory]}: {label}
            </li>
          ))}
        </ul>
      )}
      {review.comment && (
        <p className="hotel-review__comment">{review.comment}</p>
      )}
    </li>
  );
}

function SourceReviews({
  scope,
  read,
}: {
  scope: HotelReviewScope;
  read: HotelReviewClient['read'];
}) {
  const { view, loadMore, retry } = useHotelReviewPages(scope, read);
  const local = scope.source === 'local';
  const title = local
    ? 'Reviews from this portal'
    : 'Reviews from the partner portal';
  const short = local ? 'this portal' : 'the partner portal';
  const heading = useRef<HTMLHeadingElement>(null);
  const focusedAction = useRef(false);
  const busy = view.state === 'loading';
  useEffect(() => {
    if (!busy && focusedAction.current) {
      focusedAction.current = false;
      if (document.activeElement === document.body) heading.current?.focus();
    }
  }, [busy]);

  const action =
    view.state === 'unavailable'
      ? { label: 'Retry reviews', handle: retry }
      : view.state === 'expired'
        ? { label: 'Restart reviews', handle: retry }
        : view.nextCursor
          ? {
              label: busy ? 'Loading reviews' : 'Load more reviews',
              handle: loadMore,
            }
          : null;
  const id = 'hotel-reviews-' + scope.source;

  return (
    <section
      aria-labelledby={id}
      aria-busy={busy}
      className="hotel-reviews__source"
    >
      <h3 id={id} ref={heading} tabIndex={-1}>
        {title}
      </h3>
      {view.items.length > 0 && (
        <ol className="hotel-reviews__list">
          {view.items.map((review) => (
            <ReviewCard key={review.reviewId} review={review} />
          ))}
        </ol>
      )}
      {busy && <p role="status">Loading reviews from {short}…</p>}
      {view.state === 'ready' && view.items.length === 0 && (
        <p role="status">No reviews from {short}.</p>
      )}
      {view.state === 'unavailable' && (
        <p role="alert">Reviews from {short} are temporarily unavailable.</p>
      )}
      {view.state === 'missing' && (
        <p role="status">Reviews from {short} are not shared for this hotel.</p>
      )}
      {view.state === 'expired' && (
        <p role="alert">
          This review list can no longer be continued. Restart to see current
          reviews.
        </p>
      )}
      {action && (
        <button
          type="button"
          className="rs-button"
          aria-label={action.label + ' from ' + short}
          aria-disabled={busy || undefined}
          onClick={(event) => {
            if (busy) return;
            focusedAction.current =
              document.activeElement === event.currentTarget;
            action.handle();
          }}
        >
          {action.label}
        </button>
      )}
    </section>
  );
}

export function HotelPublicReviews({
  client,
  providerId,
  cityCode,
}: {
  client: HotelReviewClient;
  providerId: string;
  cityCode: string;
}) {
  const sources = (['local', 'partner'] as const).filter((source) =>
    client.sources.includes(source),
  );
  if (!sources.length) return null;
  return (
    <section className="hotel-reviews" aria-labelledby="hotel-reviews">
      <h2 id="hotel-reviews">Guest reviews</h2>
      {sources.map((source) => (
        <SourceReviews
          key={providerId + ':' + cityCode + ':' + source}
          scope={{ providerId, cityCode, source }}
          read={client.read}
        />
      ))}
    </section>
  );
}
