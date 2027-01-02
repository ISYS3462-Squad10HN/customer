import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
} from 'react';
import type { ReactNode } from 'react';
import type { PortalPageProps, PortalPages } from '../../app/App';
import { readPortalUrl, signInHref } from '../../app/routes';
import {
  ArchiveReview,
  ReviewBody,
  ReviewError,
  ReviewForm,
  ReviewLink,
} from './components';
import { isId, sameUuid } from './model';
import type { Review } from './model';
import { ReviewFailure, mergeReviews } from './service';
import { useReviewRead, useReviews } from './runtime';
import { reconcileReviews } from './reviewChanges';
import type { ReviewReceipt } from './reviewChanges';
import {
  EmptyState,
  LoadingState,
  OfflineState,
  SuccessState,
} from '../../shared/ui/StateView';
import { useOnline } from '../../shared/headless/useOnline';
import { leave } from '../../shared/headless/motion';
import '../../shared/ui/stay.css';
import './reviews.css';

export function reviewRoute(
  href: string,
): { mode: 'list' | 'create' | 'detail' | 'edit'; id?: string } | undefined {
  const path = readPortalUrl(href)?.pathname.replace(/\/$/, '');
  if (path === '/account/reviews') return { mode: 'list' };
  const own = path?.match(/^\/account\/reviews\/([^/]+)(\/edit)?$/);
  if (own && isId(own[1]))
    return { mode: own[2] ? 'edit' : 'detail', id: own[1] };
  const stay = path?.match(/^\/trips\/([^/]+)\/review$/);
  return stay && isId(stay[1]) ? { mode: 'create', id: stay[1] } : undefined;
}
function ReviewBoundary({
  children,
  href,
}: {
  children: ReactNode;
  href: string;
}) {
  const { refused } = useReviews();
  const online = useOnline();
  return (
    <section className="reviews-page rs-stay">
      {!online && <OfflineState />}
      {refused ? (
        <>
          <h1>My reviews</h1>
          <ReviewError kind="unauthorized" />
          <ReviewLink href={signInHref(href)}>Sign in</ReviewLink>
        </>
      ) : (
        children
      )}
    </section>
  );
}
export function ReviewsRoute(props: PortalPageProps) {
  const route = reviewRoute(props.href);
  return (
    <ReviewBoundary href={props.href}>
      {!route ? (
        <>
          <h1>Review link unavailable</h1>
          <ReviewLink href="/account/reviews">My reviews</ReviewLink>
        </>
      ) : route.mode === 'list' ? (
        <ReviewsList />
      ) : route.mode === 'detail' ? (
        <OwnedReview key={route.id} id={route.id!} navigate={props.navigate} />
      ) : (
        <ReviewEditor
          key={`${route.mode}:${route.id}`}
          id={route.id!}
          editing={route.mode === 'edit'}
          navigate={props.navigate}
        />
      )}
    </ReviewBoundary>
  );
}
// Use these slots alongside other feature pages in #173's existing shared App.
export const reviewPages: PortalPages = {
  reviews: ReviewsRoute,
  review: ReviewsRoute,
  editReview: ReviewsRoute,
  writeReview: ReviewsRoute,
};

export function ReviewsList() {
  const { service, notice, changes } = useReviews();
  const [receipts, setReceipts] = useState(
    () => new Map<string, ReviewReceipt>(),
  );
  const [request, setRequest] = useState<{
    cursor: string | null;
    previous: Review[];
    seen: string[];
  }>({ cursor: null, previous: [], seen: [] });
  const load = useCallback(
    async (signal: AbortSignal) => {
      const page = await service.list(request.cursor, signal);
      return {
        ...page,
        items: mergeReviews(
          request.previous,
          page,
          request.cursor,
          request.seen,
        ),
      };
    },
    [service, request],
  );
  const result = useReviewRead(load);
  const rows = result.value?.items ?? request.previous;
  const items = reconcileReviews(rows, receipts);
  const cursor = result.value?.nextCursor ?? null;
  const heading = useRef<HTMLHeadingElement>(null);
  const more = useRef<HTMLButtonElement>(null);
  const list = useRef<HTMLUListElement>(null);
  const pendingFrom = useRef<Set<string> | null>(null);
  useEffect(
    () =>
      changes.subscribe((receipt) => {
        pendingFrom.current = null;
        const active = document.activeElement;
        if (
          receipt.action === 'archived' &&
          active instanceof HTMLAnchorElement &&
          sameUuid(
            reviewRoute(active.getAttribute('href') ?? '')?.id,
            receipt.reviewId,
          )
        )
          heading.current?.focus();
        const apply = () =>
          setReceipts((previous) =>
            new Map(previous).set(receipt.reviewId.toLowerCase(), receipt),
          );
        const row =
          receipt.action === 'archived' &&
          list.current?.querySelector<HTMLElement>(
            `[data-review-row="${receipt.reviewId.toLowerCase()}"]`,
          );
        if (row) void leave(row).then(apply);
        else apply();
      }),
    [changes],
  );
  useLayoutEffect(() => {
    if (result.loading || pendingFrom.current === null) return;
    if (!result.error && document.activeElement === more.current) {
      const previous = pendingFrom.current;
      const first = [
        ...(list.current?.querySelectorAll<HTMLAnchorElement>(
          '[data-review-open]',
        ) ?? []),
      ].find((link) => {
        const id = reviewRoute(link.getAttribute('href') ?? '')?.id;
        return id && !previous.has(id.toLowerCase());
      });
      (first ?? heading.current)?.focus();
    }
    pendingFrom.current = null;
  }, [result.loading, result.error, result.value]);
  return (
    <>
      <div className="review-heading">
        <h1 ref={heading} tabIndex={-1}>
          My reviews
        </h1>
        <button
          className="rs-button"
          type="button"
          onClick={() => {
            heading.current?.focus();
            pendingFrom.current = null;
            setReceipts(new Map());
            setRequest({ cursor: null, previous: [], seen: [] });
          }}
        >
          Refresh reviews
        </button>
      </div>
      {notice && <SuccessState title={notice} />}
      {result.error && (
        <ReviewError
          kind={result.error}
          retry={() => {
            heading.current?.focus();
            pendingFrom.current = null;
            result.retry();
          }}
        />
      )}
      {result.loading && <LoadingState label="Loading reviews…" />}
      {!result.loading &&
        !result.error &&
        items.length === 0 &&
        cursor === null && (
          <EmptyState
            title="You have no active reviews"
            action={
              <ReviewLink
                className="rs-button rs-button--primary"
                href="/trips"
              >
                View your trips
              </ReviewLink>
            }
          >
            Open an eligible stay in Trips to write one.
          </EmptyState>
        )}
      {!result.loading &&
        !result.error &&
        items.length === 0 &&
        cursor !== null && (
          <p role="status">
            Loaded reviews have changed. Load more or refresh reviews.
          </p>
        )}
      <ul className="review-list" ref={list}>
        {items.map((review) => (
          <li
            className="review-panel"
            key={review.reviewId.toLowerCase()}
            data-review-row={review.reviewId.toLowerCase()}
          >
            <h2>
              <ReviewLink open href={`/account/reviews/${review.reviewId}`}>
                Review for stay {review.bookingId.slice(-8)}
              </ReviewLink>
            </h2>
            <p>Overall: {review.overall}/5</p>
            <p className="review-comment">
              {review.comment
                ? Array.from(review.comment).slice(0, 240).join('') +
                  (Array.from(review.comment).length > 240 ? '…' : '')
                : 'No comment.'}
            </p>
          </li>
        ))}
      </ul>
      {(rows.length > 0 || items.length > 0 || cursor !== null) && (
        <button
          className="rs-button"
          ref={more}
          type="button"
          aria-disabled={result.loading || cursor === null}
          onClick={() => {
            if (!cursor || result.loading) return;
            pendingFrom.current = new Set(
              items.map((row) => row.reviewId.toLowerCase()),
            );
            setRequest({
              cursor,
              previous: rows,
              seen:
                request.cursor === null
                  ? request.seen
                  : [...request.seen, request.cursor],
            });
          }}
        >
          {result.loading
            ? 'Loading more…'
            : result.error
              ? 'More reviews unavailable'
              : cursor
                ? 'Load more reviews'
                : 'All reviews loaded'}
        </button>
      )}
    </>
  );
}
// Receipts are retained only by this mounted view in the current login.
function useAcknowledgedReview(id: string, source?: Review) {
  const { changes } = useReviews();
  const heading = useRef<HTMLHeadingElement>(null);
  const content = useRef<HTMLDivElement>(null);
  const [receipts, setReceipts] = useState(
    () => new Map<string, ReviewReceipt>(),
  );
  useLayoutEffect(
    () =>
      changes.subscribe((receipt) => {
        if (sameUuid(receipt.reviewId, id)) {
          if (
            receipt.action === 'archived' &&
            content.current?.contains(document.activeElement)
          )
            heading.current?.focus();
          setReceipts(new Map([[id.toLowerCase(), receipt]]));
        }
      }),
    [changes, id],
  );
  return {
    heading,
    content,
    review: reconcileReviews(source ? [source] : [], receipts)[0],
    archived: receipts.get(id.toLowerCase())?.action === 'archived',
  };
}
function OwnedReview({
  id,
  navigate,
}: {
  id: string;
  navigate: (href: string) => void;
}) {
  const { service } = useReviews();
  const load = useCallback(
    (signal: AbortSignal) => service.get(id, signal),
    [service, id],
  );
  const loadOptions = useCallback(
    (signal: AbortSignal) => service.options(signal),
    [service],
  );
  const result = useReviewRead(load);
  // The public feedback catalogue supplies labels, not ownership or saved scores.
  // Its failure must not prevent an authorized customer from viewing or removing a review.
  const catalogue = useReviewRead(loadOptions);
  const current = useAcknowledgedReview(id, result.value);
  const { heading } = current;
  return (
    <>
      <h1 ref={heading} tabIndex={-1}>
        My review
      </h1>
      {result.loading && <LoadingState label="Loading your review…" />}
      {result.error && (
        <ReviewError
          kind={result.error}
          retry={() => {
            heading.current?.focus();
            result.retry();
          }}
        />
      )}
      {current.archived && (
        <p role="status">Review removed from active reviews.</p>
      )}
      {result.value && current.review && !current.archived && (
        <div ref={current.content} className="review-content">
          <ReviewBody options={catalogue.value} review={current.review} />
          {catalogue.loading && <p role="status">Loading feedback labels…</p>}
          {catalogue.error && (
            <div className="rs-status" role="status">
              <p>
                Feedback labels are temporarily unavailable. Your saved
                scores and comment are still shown.
              </p>
              <button
                className="rs-button"
                type="button"
                onClick={() => {
                  heading.current?.focus();
                  catalogue.retry();
                }}
              >
                Retry feedback labels
              </button>
            </div>
          )}
          <div className="review-actions">
            <ReviewLink href={`/account/reviews/${id}/edit`}>
              Edit review
            </ReviewLink>
            <ArchiveReview review={current.review} navigate={navigate} />
          </div>
        </div>
      )}
      <ReviewLink href="/account/reviews">My reviews</ReviewLink>
    </>
  );
}
function ReviewEditor({
  id,
  editing,
  navigate,
}: {
  id: string;
  editing: boolean;
  navigate: (href: string) => void;
}) {
  const { service } = useReviews();
  const load = useCallback(
    async (signal: AbortSignal) => {
      const [options, original] = await Promise.all([
        service.options(signal),
        editing ? service.get(id, signal) : Promise.resolve(undefined),
      ]);
      return { options, original };
    },
    [service, id, editing],
  );
  const result = useReviewRead(load);
  const current = useAcknowledgedReview(id, result.value?.original);
  const { heading } = current;
  return (
    <>
      <h1 ref={heading} tabIndex={-1}>
        {editing ? 'Edit your review' : 'Review your stay'}
      </h1>
      {result.loading && <LoadingState label="Loading review editor…" />}
      {result.error && (
        <ReviewError
          kind={result.error}
          retry={() => {
            heading.current?.focus();
            result.retry();
          }}
        />
      )}
      {current.archived && (
        <>
          <p role="status">Review removed from active reviews.</p>
          <ReviewLink href="/account/reviews">My reviews</ReviewLink>
        </>
      )}
      {result.value && !current.archived && (
        <div ref={current.content} className="review-content">
          <EditorReady
            {...result.value}
            original={current.review}
            bookingId={result.value.original?.bookingId ?? id}
            navigate={navigate}
          />
        </div>
      )}
    </>
  );
}
function EditorReady(
  props: Omit<
    Parameters<typeof ReviewForm>[0],
    'eligibility' | 'retryEligibility'
  >,
) {
  const { eligibility } = useReviews();
  const load = useCallback(
    async (signal: AbortSignal) => {
      const value = props.original
        ? 'eligible'
        : await eligibility(props.bookingId, signal);
      if (
        value !== 'eligible' &&
        value !== 'ineligible' &&
        value !== 'check-on-publish'
      )
        throw new ReviewFailure('unavailable');
      return value;
    },
    [eligibility, props.original, props.bookingId],
  );
  const result = useReviewRead(load);
  return (
    <ReviewForm
      {...props}
      eligibility={
        result.loading
          ? 'checking'
          : result.error
            ? 'unavailable'
            : result.value!
      }
      retryEligibility={result.retry}
    />
  );
}
