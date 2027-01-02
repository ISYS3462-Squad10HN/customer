import { useEffect, useRef, useState } from 'react';
import { resourceId, watchDiscovery } from './discoveryRequest';
import { isRecord, validTimestamp } from './ratingSummary';

const categories = ['SERVICE', 'FRIENDLINESS', 'ROOM'] as const;
type Category = (typeof categories)[number];
export const HOTEL_REVIEW_PAGE_SIZE = 10;

export type HotelReviewSource = 'local' | 'partner';
export type HotelReviewScope = {
  providerId: string;
  cityCode: string;
  source: HotelReviewSource;
};

export type HotelPublicReview = {
  reviewId: string;
  reviewerName: string;
  overall: number;
  subcategoryScores: Partial<Record<Category, number>> | null;
  presetFeedback: { subcategory: Category; label: string }[];
  comment: string | null;
  createdAt: string;
  updatedAt: string;
};

export type HotelReviewClient = {
  sources: readonly HotelReviewSource[];
  // The future browser adapter must enforce provider/market ownership server-side and
  // exchange only a source-scoped CP cursor, never a private or broker cursor.
  read: (
    scope: HotelReviewScope & {
      limit: typeof HOTEL_REVIEW_PAGE_SIZE;
      cursor?: string;
      signal: AbortSignal;
    },
  ) => Promise<
    | { kind: 'ok'; page: unknown }
    | { kind: 'unavailable' | 'missing' | 'expired' }
  >;
};

function score(value: unknown): value is number {
  return (
    typeof value === 'number' &&
    Number.isInteger(value) &&
    value >= 1 &&
    value <= 5
  );
}

function category(value: unknown): value is Category {
  return categories.some((known) => value === known);
}

function publicReview(value: unknown): HotelPublicReview | undefined {
  if (!isRecord(value)) return;
  const {
    reviewId,
    reviewerName,
    overall,
    subcategoryScores,
    presetFeedback,
    comment,
    createdAt,
    updatedAt,
  } = value;
  if (
    typeof reviewId !== 'string' ||
    !resourceId.test(reviewId) ||
    typeof reviewerName !== 'string' ||
    !reviewerName.trim() ||
    !score(overall) ||
    !validTimestamp(createdAt) ||
    !validTimestamp(updatedAt) ||
    Date.parse(updatedAt) < Date.parse(createdAt) ||
    (comment !== null &&
      (typeof comment !== 'string' ||
        comment.split(/\p{White_Space}+/u).filter(Boolean).length > 1_000)) ||
    !Array.isArray(presetFeedback) ||
    presetFeedback.length > 6
  )
    return;

  let scores: HotelPublicReview['subcategoryScores'] = null;
  if (subcategoryScores !== null) {
    if (!isRecord(subcategoryScores)) return;
    const entries = Object.entries(subcategoryScores);
    if (!entries.length) return;
    const checked: Partial<Record<Category, number>> = {};
    for (const [key, value] of entries) {
      if (!category(key) || !score(value)) return;
      checked[key] = value;
    }
    scores = checked;
  }

  const labels: HotelPublicReview['presetFeedback'] = [];
  for (const label of presetFeedback) {
    if (
      !isRecord(label) ||
      !category(label.subcategory) ||
      typeof label.label !== 'string' ||
      !label.label.trim() ||
      Array.from(label.label).length > 120 ||
      labels.filter((item) => item.subcategory === label.subcategory).length >=
        2
    )
      return;
    labels.push({ subcategory: label.subcategory, label: label.label });
  }

  // Return only fields in the public projection. Never retain arbitrary upstream fields.
  return {
    reviewId: reviewId.toLowerCase(),
    reviewerName,
    overall,
    subcategoryScores: scores,
    presetFeedback: labels,
    comment,
    createdAt,
    updatedAt,
  };
}

function readPage(value: unknown, scope: HotelReviewScope) {
  if (
    !isRecord(value) ||
    typeof value.providerId !== 'string' ||
    value.providerId.toLowerCase() !== scope.providerId.toLowerCase() ||
    value.cityCode !== scope.cityCode ||
    value.source !== scope.source ||
    !Array.isArray(value.items) ||
    value.items.length > HOTEL_REVIEW_PAGE_SIZE ||
    (value.nextCursor !== null &&
      (typeof value.nextCursor !== 'string' ||
        !value.nextCursor.trim() ||
        value.nextCursor.length > 1024 ||
        value.items.length === 0))
  )
    return;
  const items: HotelPublicReview[] = [];
  for (const item of value.items) {
    const review = publicReview(item);
    const last = items.at(-1);
    if (
      !review ||
      (last && Date.parse(last.createdAt) < Date.parse(review.createdAt))
    )
      return;
    items.push(review);
  }
  return { items, nextCursor: value.nextCursor };
}

type ReviewView = {
  state: 'loading' | 'ready' | 'unavailable' | 'missing' | 'expired';
  items: HotelPublicReview[];
  nextCursor: string | null;
  seenCursors: readonly string[];
};

export function useHotelReviewPages(
  { providerId, cityCode, source }: HotelReviewScope,
  read: HotelReviewClient['read'],
) {
  const [request, setRequest] = useState<{ cursor?: string; attempt: number }>({
    attempt: 0,
  });
  const [view, setView] = useState<ReviewView>({
    state: 'loading',
    items: [],
    nextCursor: null,
    seenCursors: [],
  });
  const pending = useRef(true);

  useEffect(() => {
    const scope = { providerId, cityCode, source };
    return watchDiscovery(
      async (signal) => {
        try {
          return await read({
            ...scope,
            limit: HOTEL_REVIEW_PAGE_SIZE,
            ...(request.cursor ? { cursor: request.cursor } : {}),
            signal,
          });
        } catch {
          return { kind: 'unavailable' as const };
        }
      },
      (result) => {
        pending.current = false;
        const page =
          result.kind === 'ok' ? readPage(result.page, scope) : undefined;
        setView((previous) => {
          if (result.kind === 'missing' || result.kind === 'expired')
            return {
              state: result.kind,
              items: [],
              nextCursor: null,
              seenCursors: [],
            };
          // Treat looping cursors as a failed continuation, not a verified empty page.
          const next = page?.nextCursor;
          const repeated = next != null && previous.seenCursors.includes(next);
          if (!page || repeated) return { ...previous, state: 'unavailable' };

          const existing = request.cursor ? previous.items : [];
          const seen = new Set(existing.map((review) => review.reviewId));
          const items = page.items.filter((review) => {
            if (seen.has(review.reviewId)) return false;
            seen.add(review.reviewId);
            return true;
          });
          const last = existing.at(-1);
          if (
            last &&
            items.some(
              (review) =>
                Date.parse(review.createdAt) > Date.parse(last.createdAt),
            )
          )
            return { ...previous, state: 'unavailable' };
          return {
            state: 'ready',
            items: [...existing, ...items],
            nextCursor: page.nextCursor,
            seenCursors:
              next == null
                ? previous.seenCursors
                : [...previous.seenCursors, next],
          };
        });
      },
    );
  }, [providerId, cityCode, source, read, request]);

  function load(cursor?: string) {
    if (pending.current) return;
    pending.current = true;
    setView((previous) => ({
      state: 'loading',
      items: cursor ? previous.items : [],
      nextCursor: cursor ?? null,
      seenCursors: cursor ? previous.seenCursors : [],
    }));
    setRequest((previous) => ({ cursor, attempt: previous.attempt + 1 }));
  }

  return {
    view,
    loadMore: () => {
      if (view.nextCursor) load(view.nextCursor);
    },
    retry: () => load(view.nextCursor ?? undefined),
  };
}
