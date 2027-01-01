import { useEffect, useId, useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { followPortalLink } from '../../app/navigation';
import { useDialog } from '../../shared/headless/useDialog';
import { useMultiSelect } from '../../shared/headless/useMultiSelect';
import {
  band,
  categories,
  changeScore,
  commentSize,
  draftFrom,
  emptyDraft,
  isId,
  patchFrom,
  rebaseDraft,
  validateDraft,
  writeFrom,
} from './model';
import type { Category, Draft, FeedbackOptions, Review } from './model';
import type { FailureKind } from './service';
import { useReviews } from './runtime';
import { useReviewAction } from './useReviewAction';
import { useOnline } from '../../shared/headless/useOnline';
import { leave } from '../../shared/headless/motion';

/** The button keeps its width: the other label reserves room without adding text. */
function Morph({
  busy,
  idle,
  working,
}: {
  busy: boolean;
  idle: string;
  working: string;
}) {
  const label = busy ? working : idle;
  return (
    <span className="rs-morph-hold" data-morph-alt={busy ? idle : working}>
      <span key={label} className="rs-swap-in">
        {label}
      </span>
    </span>
  );
}

export function ReviewLink({
  href,
  children,
  open,
  className,
}: {
  href: string;
  children: ReactNode;
  open?: boolean;
  className?: string;
}) {
  return (
    <a
      className={className}
      data-review-open={open || undefined}
      href={href}
      onClick={(event) => followPortalLink(event, href)}
    >
      {children}
    </a>
  );
}
export const failureMessages: Record<FailureKind, string> = {
  unauthorized: 'Sign in again to view your reviews.',
  'not-found': 'This review is not available to your account.',
  'unsupported-encoding':
    'We couldn’t send this review in the format received. Your draft is still here. Copy it before refreshing the page.',
  'too-large':
    'This review is too large to send. Your draft is still here. Shorten the comment and try again.',
  'rate-limited':
    'Too many requests. Wait a moment, then try again. Your draft is still here.',
  validation:
    'The review was not accepted. Check your scores, feedback and booking eligibility. Your draft is retained.',
  ineligible: 'This stay is not eligible for a review. Your draft is retained.',
  'not-yet-allowed':
    'It is too early to review this stay. Your draft is retained. Check current eligibility before publishing.',
  conflict:
    'A review already exists for this stay. Check My reviews before submitting again.',
  unavailable:
    'Review information is temporarily unavailable. Please try again.',
  invalid: 'Review information could not be verified.',
  uncertain:
    'We could not confirm the result. Check My reviews before making another change. Your draft is retained; no automatic retry will be made.',
};
export function ReviewError({
  kind,
  retry,
  eligibleFrom,
}: {
  kind: FailureKind;
  retry?: () => void;
  eligibleFrom?: string;
}) {
  return (
    <div className="rs-status rs-status--error" role="alert">
      <p>{failureMessages[kind]}</p>
      {kind === 'not-yet-allowed' && eligibleFrom && (
        <p>
          You can review from{' '}
          <time dateTime={eligibleFrom}>{eligibleFrom}</time>.
        </p>
      )}
      {retry && (kind === 'unavailable' || kind === 'invalid') && (
        <button className="rs-button" type="button" onClick={retry}>
          Retry
        </button>
      )}
    </div>
  );
}

/** #100 supplies trusted current eligibility; a date or missing reviewId is insufficient. */
export function ReviewEntryLink({
  bookingId,
  eligibility,
  reviewId,
}: {
  bookingId: string;
  eligibility: 'eligible' | 'ineligible' | 'unavailable' | 'check-on-publish';
  reviewId?: string | null;
}) {
  if (!isId(bookingId)) return null;
  if (isId(reviewId))
    return (
      <ReviewLink href={`/account/reviews/${reviewId.toLowerCase()}`}>
        View your review
      </ReviewLink>
    );
  if (eligibility === 'eligible' || eligibility === 'check-on-publish')
    return (
      <ReviewLink href={`/trips/${bookingId.toLowerCase()}/review`}>
        {eligibility === 'check-on-publish'
          ? 'Draft a review'
          : 'Review your stay'}
      </ReviewLink>
    );
  return (
    <p>
      {eligibility === 'ineligible'
        ? 'This stay is not eligible for a review.'
        : 'Review eligibility could not be checked. Try again later.'}
    </p>
  );
}

function CategoryFields({
  category,
  draft,
  original,
  options,
  change,
  error,
  prefix,
}: {
  category: Category;
  draft: Draft;
  original?: Review;
  options: FeedbackOptions;
  change: (draft: Draft) => void;
  error?: string;
  prefix: string;
}) {
  const label = category[0]!.toUpperCase() + category.slice(1);
  const score = draft.subratings[category];
  const selected = draft.feedback[category] ?? [];
  const available = score === undefined ? [] : options[category][band(score)];
  const unavailable = selected.some(
    (code) => !available.some((option) => option.optionCode === code),
  );
  const choice = useMultiSelect({
    value: selected,
    maxSelected: 2,
    onChange: (codes) =>
      change({ ...draft, feedback: { ...draft.feedback, [category]: codes } }),
  });
  const id = `${prefix}-${category}`;
  return (
    <fieldset className="review-category">
      <legend>{label}</legend>
      <label htmlFor={id}>
        {label} score
        {original?.subratings[category] === undefined ? ' (optional)' : ''}
      </label>
      <select
        className="rs-field"
        id={id}
        value={score ?? ''}
        aria-invalid={!!error}
        aria-describedby={`${id}-help${error ? ` ${id}-error` : ''}`}
        onChange={(event) =>
          change(
            changeScore(
              draft,
              category,
              event.currentTarget.value === ''
                ? undefined
                : Number(event.currentTarget.value),
            ),
          )
        }
      >
        <option
          value=""
          disabled={original?.subratings[category] !== undefined}
        >
          Not scored
        </option>
        {[1, 2, 3, 4, 5].map((value) => (
          <option key={value} value={value}>
            {value}
          </option>
        ))}
      </select>
      <p id={`${id}-help`} className="review-help">
        {score === undefined
          ? 'Choose a score to see feedback options.'
          : 'Choose zero, one or both options.'}
      </p>
      {available.map((option) => (
        <label className="rs-choice" key={option.optionCode}>
          <input {...choice.getOptionProps(option.optionCode)} />
          {option.label}
        </label>
      ))}
      {unavailable && (
        <div className="rs-status">
          <p>
            Some saved feedback is no longer available. Clear it before saving.
          </p>
          <button
            className="rs-button"
            type="button"
            onClick={() =>
              change({
                ...draft,
                feedback: { ...draft.feedback, [category]: [] },
              })
            }
          >
            Clear {label.toLowerCase()} feedback
          </button>
        </div>
      )}
      {error && (
        <p className="review-field-error" id={`${id}-error`}>
          {error}
        </p>
      )}
    </fieldset>
  );
}

export function ReviewForm({
  bookingId,
  original,
  options,
  eligibility,
  retryEligibility,
  navigate,
}: {
  bookingId: string;
  original?: Review;
  options: FeedbackOptions;
  eligibility:
    'checking' | 'eligible' | 'ineligible' | 'unavailable' | 'check-on-publish';
  retryEligibility: () => void;
  navigate: (href: string) => void;
}) {
  const { service, publishChange } = useReviews();
  const online = useOnline();
  const [draft, setDraft] = useState<Draft>(() =>
    original ? draftFrom(original) : emptyDraft(),
  );
  const [baseline, setBaseline] = useState(original);
  if (original !== baseline) {
    setBaseline(original);
    if (original && baseline) setDraft(rebaseDraft(baseline, original, draft));
  }
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [unchanged, setUnchanged] = useState(false);
  const errorSummary = useRef<HTMLDivElement>(null);
  const progress = useRef<HTMLParagraphElement>(null);
  const eligibilityStatus = useRef<HTMLParagraphElement>(null);
  const prefix = useId();
  const action = useReviewAction(
    original ? `review:${original.reviewId}` : `booking:${bookingId}`,
  );
  const blocked =
    !!action.state ||
    action.error === 'not-found' ||
    action.error === 'conflict';
  const tooEarly = action.error === 'not-yet-allowed';
  const checkOnPublish = eligibility === 'check-on-publish';
  const canSubmit = eligibility === 'eligible' || checkOnPublish;
  const size = commentSize(draft.comment);
  const commentPolicy = service.commentPolicy ?? 'pinned';
  useEffect(() => {
    if (Object.keys(errors).length > 0) errorSummary.current?.focus();
  }, [errors]);
  function change(next: Draft) {
    setDraft(next);
    setErrors({});
    setUnchanged(false);
  }
  function submit(event: FormEvent) {
    event.preventDefault();
    if (!online || blocked || tooEarly || !canSubmit) return;
    const errors = validateDraft(
      draft,
      options,
      original && draft.comment === (original.comment ?? '')
        ? 'words-only'
        : commentPolicy,
    );
    setErrors(errors);
    if (Object.keys(errors).length) return;
    const patch = original ? patchFrom(original, draft) : null;
    if (patch && Object.keys(patch).length === 0) {
      setUnchanged(true);
      return;
    }
    progress.current?.focus();
    void action.run(
      (signal) =>
        original
          ? service.update(original.reviewId, patch!, signal)
          : service.create(writeFrom(bookingId, draft), signal),
      original ? 'Review updated.' : 'Review published.',
      (review) => navigate(`/account/reviews/${review.reviewId}`),
      (review) =>
        publishChange(
          {
            action: original ? 'updated' : 'created',
            bookingId: review.bookingId,
            reviewId: review.reviewId,
          },
          review,
        ),
    );
  }
  return (
    <form className="review-form" noValidate onSubmit={submit}>
      <p>
        This reviews the provider for CP order {bookingId.slice(-8)}.{' '}
        <ReviewLink href={`/trips/${bookingId.toLowerCase()}`}>
          View stay
        </ReviewLink>
      </p>
      <p ref={eligibilityStatus} tabIndex={-1} role="status">
        {eligibility === 'checking'
          ? 'Checking current booking eligibility…'
          : tooEarly
            ? 'Publishing is paused until current booking eligibility is checked. Your draft is kept.'
            : eligibility === 'ineligible'
              ? 'This stay is not eligible for a review. Your draft is kept while this page remains open.'
              : eligibility === 'unavailable'
                ? 'Booking eligibility is temporarily unavailable. Your draft is kept.'
                : original
                  ? 'Ready to edit your review.'
                  : checkOnPublish
                    ? 'Reviews checks booking eligibility when you submit. Drafting does not confirm eligibility.'
                    : 'Ready to review this stay.'}
      </p>
      {(eligibility === 'unavailable' ||
        tooEarly ||
        (!original && eligibility === 'ineligible')) && (
        <button
          className="rs-button"
          type="button"
          onClick={() => {
            eligibilityStatus.current?.focus();
            action.clearError();
            if (!checkOnPublish) retryEligibility();
          }}
        >
          {checkOnPublish
            ? 'Recheck on next submission'
            : tooEarly || eligibility === 'ineligible'
              ? 'Check review eligibility'
              : 'Retry eligibility check'}
        </button>
      )}
      {action.error && (
        <ReviewError kind={action.error} eligibleFrom={action.eligibleFrom} />
      )}
      {action.state === 'uncertain' && action.error !== 'uncertain' && (
        <ReviewError kind="uncertain" />
      )}
      {Object.keys(errors).length > 0 && (
        <div
          ref={errorSummary}
          tabIndex={-1}
          className="rs-status rs-status--error"
          role="alert"
        >
          <p>Please check the following fields.</p>
          <ul>
            {Object.entries(errors).map(([key, value]) => (
              <li key={key}>
                <a href={`#${prefix}-${key}`}>{value}</a>
              </li>
            ))}
          </ul>
        </div>
      )}
      <fieldset disabled={action.state === 'pending'} className="review-fields">
        <label htmlFor={`${prefix}-overall`}>
          Overall score <span>(required)</span>
        </label>
        <select
          className="rs-field"
          id={`${prefix}-overall`}
          value={draft.overall}
          aria-invalid={!!errors.overall}
          aria-describedby={
            errors.overall ? `${prefix}-overall-error` : undefined
          }
          onChange={(event) =>
            change({
              ...draft,
              overall:
                event.currentTarget.value === ''
                  ? ''
                  : Number(event.currentTarget.value),
            })
          }
        >
          <option value="">Choose Overall</option>
          {[1, 2, 3, 4, 5].map((value) => (
            <option key={value} value={value}>
              {value}
            </option>
          ))}
        </select>
        {errors.overall && (
          <p id={`${prefix}-overall-error`} className="review-field-error">
            {errors.overall}
          </p>
        )}
        <p className="review-help">
          Overall is your own rating. It is not calculated from the category
          scores.
        </p>
        <div className="review-category-grid">
          {categories.map((category) => (
            <CategoryFields
              key={category}
              category={category}
              draft={draft}
              original={original}
              options={options}
              prefix={prefix}
              error={errors[category]}
              change={change}
            />
          ))}
        </div>
        <label htmlFor={`${prefix}-comment`}>Comment (optional)</label>
        <textarea
          className="rs-field"
          rows={6}
          id={`${prefix}-comment`}
          value={draft.comment}
          aria-invalid={!!errors.comment}
          aria-describedby={`${prefix}-limits${errors.comment ? ` ${prefix}-comment-error` : ''}`}
          onChange={(event) =>
            change({ ...draft, comment: event.currentTarget.value })
          }
        />
        <p id={`${prefix}-limits`} className="review-help">
          {size.words}/1,000 words
          {commentPolicy === 'pinned' && (
            <> · {size.characters}/10,000 characters</>
          )}
          . The server validates the final review.
        </p>
        {errors.comment && (
          <p id={`${prefix}-comment-error`} className="review-field-error">
            {errors.comment}
          </p>
        )}
      </fieldset>
      {unchanged && <p role="status">No changes to save.</p>}
      <div className="review-actions">
        <button
          className="rs-button rs-button--primary"
          type="submit"
          disabled={!online || blocked || tooEarly || !canSubmit}
        >
          <Morph
            busy={action.state === 'pending'}
            idle={
              original
                ? 'Save changes'
                : checkOnPublish
                  ? 'Check and publish review'
                  : 'Publish review'
            }
            working="Saving…"
          />
        </button>
        <ReviewLink href="/account/reviews">My reviews</ReviewLink>
      </div>
      <p ref={progress} tabIndex={-1} role="status">
        {action.state === 'pending'
          ? 'Saving your review. Please wait.'
          : action.state === 'uncertain'
            ? 'Save result unconfirmed.'
            : action.error
              ? 'Review not saved. Check the message above.'
              : online
                ? 'Submit when you are ready.'
                : 'Reconnect to publish your review.'}
      </p>
      <p className="review-help">
        Drafts stay in memory on this page and are cleared when you leave or
        your session changes.
      </p>
    </form>
  );
}

export function ReviewBody({
  review,
  options,
}: {
  review: Review;
  options: FeedbackOptions;
}) {
  return (
    <article className="review-panel">
      <h2>Your provider review</h2>
      <p>
        <strong>Overall: {review.overall}/5</strong>
      </p>
      <dl className="review-category-grid">
        {categories.map((c) => (
          <div key={c}>
            <dt>{c[0]!.toUpperCase() + c.slice(1)}</dt>
            <dd>
              {review.subratings[c] === undefined
                ? 'Not scored'
                : `${review.subratings[c]}/5`}
            </dd>
            {(review.feedback[c] ?? []).map((code) => (
              <dd key={code}>
                {Object.values(options[c])
                  .flat()
                  .find((option) => option.optionCode === code)?.label ??
                  'Feedback option unavailable'}
              </dd>
            ))}
          </div>
        ))}
      </dl>
      <p className="review-comment">{review.comment || 'No comment.'}</p>
      <p className="review-help">
        Updated <time dateTime={review.updatedAt}>{review.updatedAt}</time>
      </p>
    </article>
  );
}

export function ArchiveReview({
  review,
  navigate,
}: {
  review: Review;
  navigate: (href: string) => void;
}) {
  const { service, publishChange } = useReviews();
  const online = useOnline();
  const dialog = useDialog();
  const heading = useRef<HTMLHeadingElement>(null);
  const keep = useRef<HTMLButtonElement>(null);
  const action = useReviewAction(`review:${review.reviewId}`);
  return (
    <>
      <button
        className="rs-button rs-button--danger"
        type="button"
        disabled={!online || !!action.state}
        onClick={(event) => {
          dialog.openDialog(event.currentTarget);
          keep.current?.focus();
        }}
      >
        Remove review
      </button>
      {!online && <p className="review-help">Reconnect to remove it.</p>}
      {action.state === 'uncertain' && <ReviewError kind="uncertain" />}
      <dialog
        {...dialog.dialogProps}
        className="review-dialog"
        onCancel={(event) => {
          if (action.state === 'pending') event.preventDefault();
        }}
      >
        <h2 ref={heading} tabIndex={-1} id={dialog.titleId}>
          Remove this review?
        </h2>
        <p>
          It will leave My reviews and active rating statistics. An archived
          record is retained.
        </p>
        {action.error && <ReviewError kind={action.error} />}
        <div className="review-actions">
          <button
            className="rs-button"
            type="button"
            ref={keep}
            disabled={action.state === 'pending'}
            onClick={dialog.closeDialog}
          >
            Keep review
          </button>
          <button
            className="rs-button rs-button--danger"
            type="button"
            disabled={!online || !!action.state || action.error === 'not-found'}
            onClick={() => {
              heading.current?.focus();
              const content =
                keep.current?.closest?.<HTMLElement>('.review-content');
              void action.run(
                async (signal) => {
                  await service.archive(review.reviewId, signal);
                  dialog.closeDialog();
                  // Animate the review out before the change removes it.
                  if (content) await leave(content);
                },
                'Review removed from active reviews.',
                () => navigate('/account/reviews'),
                () =>
                  publishChange({
                    action: 'archived',
                    bookingId: review.bookingId,
                    reviewId: review.reviewId,
                  }),
              );
            }}
          >
            <Morph
              busy={action.state === 'pending'}
              idle="Confirm removal"
              working="Removing…"
            />
          </button>
        </div>
      </dialog>
    </>
  );
}
