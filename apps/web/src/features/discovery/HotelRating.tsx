import type { RatingSummary } from './ratingSummary';

const timestamp = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'UTC',
});
const counts = new Intl.NumberFormat('en-GB');

export function RatingValue({ rating }: { rating: RatingSummary }) {
  if (rating.reviewCount === null) return <>Ratings are unavailable.</>;
  if (rating.overallAverage === null)
    return rating.missingSources.length > 0 ? (
      <>Some ratings are unavailable.</>
    ) : (
      <>No reviews yet.</>
    );
  return (
    <>
      <strong>{rating.overallAverage.toFixed(1)} out of 5</strong>
      {' · '}
      {counts.format(rating.reviewCount)}{' '}
      {rating.reviewCount === 1 ? 'review' : 'reviews'}
      {rating.missingSources.length > 0 && '. Some ratings are unavailable.'}
    </>
  );
}

export function HotelRating({ rating }: { rating: RatingSummary }) {
  return (
    <section className="hotel-rating" aria-labelledby="hotel-rating">
      <h2 id="hotel-rating">Guest rating</h2>
      <p>
        <RatingValue rating={rating} />
      </p>
      {rating.asOf && (
        <p className="hotel-rating__source-time">
          Rating data as of:{' '}
          <time dateTime={rating.asOf}>
            {timestamp.format(new Date(rating.asOf))} UTC
          </time>
        </p>
      )}
    </section>
  );
}
