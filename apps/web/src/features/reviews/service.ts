import {
  bands,
  categories,
  commentError,
  isId,
  isScore,
  sameUuid,
} from './model';
import type {
  Feedback,
  FeedbackOptions,
  Review,
  ReviewCommentPolicy,
  ReviewPatch,
  ReviewWrite,
  Scores,
} from './model';

export type FailureKind =
  | 'unauthorized'
  | 'not-found'
  | 'validation'
  | 'too-large'
  | 'rate-limited'
  | 'unsupported-encoding'
  | 'ineligible'
  | 'not-yet-allowed'
  | 'conflict'
  | 'unavailable'
  | 'invalid'
  | 'uncertain';
export class ReviewFailure extends Error {
  readonly eligibleFrom?: string;
  constructor(
    public readonly kind: FailureKind,
    eligibleFrom?: string,
  ) {
    super(kind);
    if (
      kind === 'not-yet-allowed' &&
      /^\d{4}-\d{2}-\d{2}$/.test(eligibleFrom ?? '')
    ) {
      const day = new Date(eligibleFrom + 'T00:00:00Z');
      if (
        Number.isFinite(day.getTime()) &&
        day.toISOString().slice(0, 10) === eligibleFrom
      )
        this.eligibleFrom = eligibleFrom;
    }
  }
}
export type ReviewPage = { items: Review[]; nextCursor: string | null };
export type ReviewService = {
  readonly commentPolicy?: ReviewCommentPolicy;
  list: (cursor: string | null, signal: AbortSignal) => Promise<ReviewPage>;
  get: (id: string, signal: AbortSignal) => Promise<Review>;
  options: (signal: AbortSignal) => Promise<FeedbackOptions>;
  create: (value: ReviewWrite, signal: AbortSignal) => Promise<Review>;
  update: (
    id: string,
    patch: ReviewPatch,
    signal: AbortSignal,
  ) => Promise<Review>;
  archive: (id: string, signal: AbortSignal) => Promise<void>;
};
type ReviewMethod = 'GET' | 'POST' | 'PATCH' | 'DELETE';

// Same-origin authenticated transport; honor signal/cache/redirect.
export type ReviewTransport = (
  path: string,
  init: RequestInit & { method: ReviewMethod; signal: AbortSignal },
) => Promise<Response>;
// The normal portal never infers eligibility; the create request checks it on the server.
export type ReviewEligibilityState =
  'eligible' | 'ineligible' | 'check-on-publish';
export type EligibilitySource = (
  bookingId: string,
  signal: AbortSignal,
) => Promise<ReviewEligibilityState>;
export const failureKind = (error: unknown): FailureKind =>
  error instanceof ReviewFailure ? error.kind : 'unavailable';
export function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value))
    throw new ReviewFailure('invalid');
  return value as Record<string, unknown>;
}
function content(value: unknown, commentPolicy: ReviewCommentPolicy) {
  const v = object(value);
  if (!isScore(v.overall)) throw new ReviewFailure('invalid');
  const scores = v.subratings === undefined ? {} : object(v.subratings);
  const feedback = v.feedback === undefined ? {} : object(v.feedback);
  const subratings: Scores = {};
  const codes: Feedback = {};
  for (const c of categories) {
    if (scores[c] !== undefined) {
      if (!isScore(scores[c])) throw new ReviewFailure('invalid');
      subratings[c] = scores[c];
    }
    if (feedback[c] !== undefined) {
      const list = feedback[c];
      if (
        !Array.isArray(list) ||
        list.length > 2 ||
        new Set(list).size !== list.length ||
        list.some((code) => typeof code !== 'string' || !code) ||
        (list.length > 0 && subratings[c] === undefined)
      )
        throw new ReviewFailure('invalid');
      codes[c] = [...list] as string[];
    }
  }
  if (
    v.comment !== undefined &&
    v.comment !== null &&
    typeof v.comment !== 'string'
  )
    throw new ReviewFailure('invalid');
  if (typeof v.comment === 'string' && commentError(v.comment, commentPolicy))
    throw new ReviewFailure('validation');
  return {
    overall: v.overall,
    subratings,
    feedback: codes,
    comment: typeof v.comment === 'string' ? v.comment : null,
  };
}
export function decodeReview(value: unknown): Review {
  const v = object(value);
  const timestamp = (x: unknown): x is string =>
    typeof x === 'string' &&
    /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/.test(
      x,
    ) &&
    Number.isFinite(Date.parse(x)) &&
    new Date(x.slice(0, 10) + 'T00:00:00Z').toISOString().slice(0, 10) ===
      x.slice(0, 10);
  if (
    !isId(v.reviewId) ||
    !isId(v.bookingId) ||
    !isId(v.providerId) ||
    !timestamp(v.createdAt) ||
    !timestamp(v.updatedAt) ||
    Date.parse(v.updatedAt) < Date.parse(v.createdAt)
  )
    throw new ReviewFailure('invalid');
  return {
    reviewId: v.reviewId,
    bookingId: v.bookingId,
    providerId: v.providerId,
    // The pinned read schema has no character cap.
    ...content(v, 'words-only'),
    createdAt: v.createdAt,
    updatedAt: v.updatedAt,
  };
}
export function decodeOptions(value: unknown): FeedbackOptions {
  const v = object(value);
  const result = {} as FeedbackOptions;
  const codes = new Set<string>();
  for (const c of categories) {
    const groups = object(v[c.toUpperCase()]);
    result[c] = {} as FeedbackOptions[typeof c];
    for (const b of bands) {
      const options = groups[b];
      if (!Array.isArray(options) || options.length !== 2)
        throw new ReviewFailure('invalid');
      result[c][b] = options.map((value) => {
        const option = object(value);
        if (
          typeof option.optionCode !== 'string' ||
          !option.optionCode ||
          codes.has(option.optionCode) ||
          typeof option.label !== 'string' ||
          !option.label.trim()
        )
          throw new ReviewFailure('invalid');
        codes.add(option.optionCode);
        return { optionCode: option.optionCode, label: option.label };
      });
    }
  }
  return result;
}
export function mergeReviews(
  previous: Review[],
  page: ReviewPage,
  cursor: string | null,
  seen: readonly string[],
) {
  const ids = new Set(previous.map((r) => r.reviewId.toLowerCase()));
  const added = page.items.filter((r) => {
    const id = r.reviewId.toLowerCase();
    if (ids.has(id)) return false;
    ids.add(id);
    return true;
  });
  if (
    page.nextCursor !== null &&
    (page.nextCursor === cursor ||
      seen.includes(page.nextCursor) ||
      added.length === 0)
  )
    throw new ReviewFailure('invalid');
  return [...previous, ...added];
}

export function createReviewService(
  transport: ReviewTransport,
  commentPolicy: ReviewCommentPolicy = 'pinned',
): ReviewService {
  async function request<T>(
    path: string,
    method: ReviewMethod,
    signal: AbortSignal,
    expected: number,
    decode: (v: unknown) => T,
    body?: unknown,
  ): Promise<T> {
    const write = method !== 'GET';
    if (signal.aborted) throw new ReviewFailure('unavailable');
    const controller = new AbortController();
    let rejectAbort: (reason: ReviewFailure) => void = () => undefined;
    const aborted = new Promise<never>((_, reject) => {
      rejectAbort = reject;
    });
    const abort = () => {
      controller.abort();
      rejectAbort(new ReviewFailure(write ? 'uncertain' : 'unavailable'));
    };
    const timer = setTimeout(abort, 10000);
    signal.addEventListener('abort', abort, { once: true });
    try {
      return await Promise.race([
        aborted,
        (async () => {
          const response = await transport(path, {
            method,
            signal: controller.signal,
            cache: 'no-store',
            redirect: 'error',
            headers: {
              Accept: 'application/json',
              ...(body === undefined
                ? {}
                : {
                    'Content-Type':
                      method === 'PATCH'
                        ? 'application/merge-patch+json'
                        : 'application/json',
                  }),
            },
            ...(body === undefined ? {} : { body: JSON.stringify(body) }),
          });
          if (controller.signal.aborted)
            throw new ReviewFailure(write ? 'uncertain' : 'unavailable');
          if (response.redirected)
            throw new ReviewFailure(write ? 'uncertain' : 'invalid');
          if (
            (response.status === 422 || response.status === 503) &&
            method === 'POST' &&
            path === '/api/reviews'
          ) {
            let refusal = new ReviewFailure(
              response.status === 422 ? 'validation' : 'uncertain',
            );
            try {
              if (
                response.headers
                  .get('content-type')
                  ?.split(';')[0]
                  ?.trim()
                  .toLowerCase() === 'application/json'
              ) {
                const value = object(await response.json());
                if (
                  response.status === 503 &&
                  value.code === 'REVIEW_ELIGIBILITY_UNAVAILABLE' &&
                  typeof value.message === 'string' &&
                  typeof value.traceId === 'string'
                ) {
                  refusal = new ReviewFailure('unavailable');
                } else if (
                  response.status === 422 &&
                  value.code === 'REVIEW_NOT_ALLOWED'
                ) {
                  refusal = new ReviewFailure('ineligible');
                } else if (
                  response.status === 422 &&
                  value.code === 'REVIEW_NOT_YET_ALLOWED'
                ) {
                  const date =
                    typeof value.message === 'string'
                      ? /^You can review from (\d{4}-\d{2}-\d{2})$/.exec(
                          value.message,
                        )?.[1]
                      : undefined;
                  refusal = new ReviewFailure('not-yet-allowed', date);
                }
              }
            } catch {
              // A malformed optional error body cannot turn a known refusal into success.
            }
            if (controller.signal.aborted) throw new ReviewFailure('uncertain');
            throw refusal;
          }
          if (write && response.status === 429) {
            // The typed gateway response is a pre-dispatch refusal, not an unknown write.
            let throttled = false;
            try {
              const retryAfter = response.headers.get('Retry-After') ?? '';
              if (
                /^[1-9]\d*$/.test(retryAfter) &&
                response.headers
                  .get('content-type')
                  ?.split(';')[0]
                  ?.trim()
                  .toLowerCase() === 'application/json'
              ) {
                const value = object(await response.json());
                throttled =
                  value.code === 'RATE_LIMITED' &&
                  typeof value.message === 'string' &&
                  typeof value.traceId === 'string';
              }
            } catch {
              // A bare or malformed 429 is not verified gateway evidence.
            }
            if (controller.signal.aborted) throw new ReviewFailure('uncertain');
            throw new ReviewFailure(throttled ? 'rate-limited' : 'uncertain');
          }
          if (method === 'POST' || method === 'PATCH') {
            if (response.status === 413) throw new ReviewFailure('too-large');
            if (response.status === 415)
              throw new ReviewFailure('unsupported-encoding');
          }
          const error = (
            {
              401: 'unauthorized',
              403:
                method === 'GET' && path.includes('/reviews/')
                  ? 'not-found'
                  : 'unauthorized',
              404: 'not-found',
              400: 'validation',
              409: 'conflict',
              422: 'validation',
            } as Record<number, FailureKind>
          )[response.status];
          if (error) throw new ReviewFailure(error);
          if (response.status !== expected)
            throw new ReviewFailure(
              write
                ? 'uncertain'
                : response.status >= 500 || response.status === 429
                  ? 'unavailable'
                  : 'invalid',
            );
          if (expected === 204) return decode(undefined);
          if (
            response.headers
              .get('content-type')
              ?.split(';')[0]
              ?.trim()
              .toLowerCase() !== 'application/json'
          )
            throw new ReviewFailure(write ? 'uncertain' : 'invalid');
          let value: unknown;
          try {
            value = await response.json();
          } catch {
            throw new ReviewFailure(write ? 'uncertain' : 'invalid');
          }
          if (controller.signal.aborted)
            throw new ReviewFailure(write ? 'uncertain' : 'unavailable');
          try {
            return decode(value);
          } catch {
            throw new ReviewFailure(write ? 'uncertain' : 'invalid');
          }
        })(),
      ]);
    } catch (error) {
      throw error instanceof ReviewFailure
        ? error
        : new ReviewFailure(write ? 'uncertain' : 'unavailable');
    } finally {
      clearTimeout(timer);
      signal.removeEventListener('abort', abort);
    }
  }
  function path(id: string) {
    if (!isId(id)) throw new ReviewFailure('invalid');
    return `/api/reviews/${encodeURIComponent(id)}`;
  }
  return {
    commentPolicy,
    options: (signal) =>
      request(
        '/api/reviews/feedback-options',
        'GET',
        signal,
        200,
        decodeOptions,
      ),
    list: (cursor, signal) => {
      if (cursor !== null && !cursor) throw new ReviewFailure('invalid');
      const query = new URLSearchParams({ limit: '20' });
      if (cursor !== null) query.set('cursor', cursor);
      return request(`/api/reviews?${query}`, 'GET', signal, 200, (value) => {
        const v = object(value);
        if (
          !Array.isArray(v.items) ||
          v.items.length > 20 ||
          !(
            v.nextCursor === null ||
            (typeof v.nextCursor === 'string' && v.nextCursor.length > 0)
          )
        )
          throw new ReviewFailure('invalid');
        return { items: v.items.map(decodeReview), nextCursor: v.nextCursor };
      });
    },
    get: (id, signal) =>
      request(path(id), 'GET', signal, 200, (value) => {
        const review = decodeReview(value);
        if (!sameUuid(review.reviewId, id)) throw new ReviewFailure('invalid');
        return review;
      }),
    create: (value, signal) => {
      if (!isId(value.bookingId)) throw new ReviewFailure('invalid');
      const body = {
        bookingId: value.bookingId,
        ...content(value, commentPolicy),
      };
      return request(
        '/api/reviews',
        'POST',
        signal,
        201,
        (response) => {
          const review = decodeReview(response);
          if (!sameUuid(review.bookingId, value.bookingId))
            throw new ReviewFailure('invalid');
          return review;
        },
        body,
      );
    },
    update: (id, patch, signal) => {
      const allowed: ReviewPatch = {};
      if (Object.hasOwn(patch, 'overall')) {
        if (!isScore(patch.overall)) throw new ReviewFailure('validation');
        allowed.overall = patch.overall;
      }
      if (Object.hasOwn(patch, 'subratings')) {
        const scores = object(patch.subratings);
        allowed.subratings = {};
        for (const c of categories)
          if (Object.hasOwn(scores, c)) {
            if (!isScore(scores[c])) throw new ReviewFailure('validation');
            allowed.subratings[c] = scores[c];
          }
      }
      if (Object.hasOwn(patch, 'feedback')) {
        const feedback = object(patch.feedback);
        allowed.feedback = {};
        for (const c of categories)
          if (Object.hasOwn(feedback, c)) {
            const codes = feedback[c];
            if (
              !Array.isArray(codes) ||
              codes.length > 2 ||
              new Set(codes).size !== codes.length ||
              codes.some((code) => typeof code !== 'string' || !code)
            )
              throw new ReviewFailure('validation');
            allowed.feedback[c] = [...codes] as string[];
          }
      }
      if (Object.hasOwn(patch, 'comment')) {
        if (patch.comment !== null && typeof patch.comment !== 'string')
          throw new ReviewFailure('validation');
        if (commentError(patch.comment ?? '', commentPolicy))
          throw new ReviewFailure('validation');
        allowed.comment = patch.comment;
      }
      if (Object.keys(allowed).length === 0)
        throw new ReviewFailure('validation');
      return request(
        path(id),
        'PATCH',
        signal,
        200,
        (response) => {
          const review = decodeReview(response);
          if (!sameUuid(review.reviewId, id))
            throw new ReviewFailure('invalid');
          return review;
        },
        allowed,
      );
    },
    archive: (id, signal) =>
      request(path(id), 'DELETE', signal, 204, () => undefined),
  };
}
