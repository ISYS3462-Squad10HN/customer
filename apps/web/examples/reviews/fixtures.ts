import { draftFrom, validateDraft } from '../../src/features/reviews/model';
import type {
  FeedbackOptions,
  Review,
  ReviewCommentPolicy,
  ReviewPatch,
  ReviewWrite,
} from '../../src/features/reviews/model';
import {
  createReviewService,
  decodeOptions,
  ReviewFailure,
} from '../../src/features/reviews/service';
import type { ReviewTransport } from '../../src/features/reviews/service';

// Exact feedback example from the pinned browser OpenAPI c00d75c, not a production catalogue.
export const catalogue = {
  SERVICE: {
    '1_2_STARS': [
      { optionCode: 'SERVICE_SLOW', label: 'Staff were slow to respond' },
      { optionCode: 'SERVICE_FOOD_POOR', label: 'The food was poor' },
    ],
    '3_STARS': [
      { optionCode: 'SERVICE_ADEQUATE', label: 'The service was adequate' },
      { optionCode: 'SERVICE_FOOD_OK', label: 'The food was okay' },
    ],
    '4_5_STARS': [
      { optionCode: 'SERVICE_FOOD_DELICIOUS', label: 'The food is delicious' },
      {
        optionCode: 'SERVICE_CONVENIENT',
        label: 'The services are highly convenient and efficient',
      },
    ],
  },
  FRIENDLINESS: {
    '1_2_STARS': [
      { optionCode: 'STAFF_RUDE', label: 'Staff were unfriendly' },
      {
        optionCode: 'STAFF_UNHELPFUL',
        label: 'Staff did not help with requests',
      },
    ],
    '3_STARS': [
      { optionCode: 'STAFF_POLITE', label: 'Staff were polite' },
      { optionCode: 'STAFF_AVAILABLE', label: 'Staff were around when needed' },
    ],
    '4_5_STARS': [
      { optionCode: 'STAFF_WELCOMING', label: 'The host was very welcoming' },
      {
        optionCode: 'STAFF_HELPFUL',
        label: 'Staff went out of their way to help',
      },
    ],
  },
  ROOM: {
    '1_2_STARS': [
      { optionCode: 'ROOM_DIRTY', label: 'The room was not clean' },
      { optionCode: 'ROOM_NOISY', label: 'The room was noisy' },
    ],
    '3_STARS': [
      { optionCode: 'ROOM_BASIC', label: 'The room was basic but fine' },
      { optionCode: 'ROOM_AS_PICTURED', label: 'The room matched the photos' },
    ],
    '4_5_STARS': [
      { optionCode: 'ROOM_CLEAN', label: 'The room was spotless' },
      { optionCode: 'ROOM_COMFORTABLE', label: 'The bed was very comfortable' },
    ],
  },
};
export const feedbackOptions: FeedbackOptions = decodeOptions(catalogue);
export const bookingId = 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1002';
export const reviewId = 'e345d98b-b0ed-4a8f-bec0-2ac6e27d0004';
export const sampleReview: Review = {
  reviewId,
  bookingId,
  providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
  overall: 5,
  subratings: { service: 5, friendliness: 4, room: 5 },
  feedback: {
    service: ['SERVICE_FOOD_DELICIOUS'],
    friendliness: [],
    room: ['ROOM_CLEAN'],
  },
  comment: 'Clean rooms and a very welcoming host.',
  createdAt: '2027-01-12T20:00:00Z',
  updatedAt: '2027-01-12T20:00:00Z',
};
export const eligibleBooking = 'ab004e2e-8a21-7bd0-8c15-1e33cb4d1003';
export type Scenario =
  | 'normal'
  | 'empty'
  | 'ineligible'
  | 'too-early'
  | 'pp-unavailable'
  | 'unavailable'
  | 'unauthorized'
  | 'removed'
  | 'lost-write';
export function createFixture(commentPolicy: ReviewCommentPolicy = 'pinned') {
  let scenario: Scenario = 'normal';
  let account = 'a';
  let sequence = 5;
  let hold = false;
  let release: (() => void) | undefined;
  const rows = new Map<string, Review>();
  const owners = new Map<string, string>();
  const usedBookings = new Set<string>();
  for (let n = 0; n < 5; n++) {
    const id =
      n === 0
        ? reviewId
        : `e345d98b-b0ed-4a8f-bec0-${String(n).padStart(12, '0')}`;
    const stay =
      n === 0
        ? bookingId
        : `ab004e2e-8a21-7bd0-8c15-${String(n).padStart(12, '0')}`;
    rows.set(id, {
      ...structuredClone(sampleReview),
      reviewId: id,
      bookingId: stay,
    });
    owners.set(id, 'a');
    usedBookings.add(stay);
  }
  const calls: {
    path: string;
    method: string;
    body: unknown;
    account: string;
  }[] = [];
  const json = (value: unknown, status = 200) =>
    new Response(JSON.stringify(value), {
      status,
      headers: { 'Content-Type': 'application/json' },
    });
  const transport: ReviewTransport = async (path, init) => {
    const owner = account;
    const method = init.method ?? 'GET';
    const body: unknown =
      typeof init.body === 'string' ? JSON.parse(init.body) : undefined;
    calls.push({ path, method, body, account: owner });
    init.signal.throwIfAborted();
    if (path === '/api/reviews/feedback-options') return json(catalogue);
    if (scenario === 'unauthorized') return json({}, 401);
    if (scenario === 'unavailable') return json({}, 503);
    const id = path.split('?')[0]!.split('/')[3]?.toLowerCase();
    const review = id && owners.get(id) === owner ? rows.get(id) : undefined;
    if (method !== 'GET' && hold) {
      hold = false;
      await new Promise<void>((resolve) => {
        const timer = setTimeout(resolve, 5000);
        release = () => {
          clearTimeout(timer);
          resolve();
        };
      });
    }
    if (method === 'GET' && !id) {
      const cursor = new URL(path, 'https://fixture.invalid').searchParams.get(
        'cursor',
      );
      const list =
        scenario === 'empty'
          ? []
          : [...rows.values()].filter((r) => owners.get(r.reviewId) === owner);
      const start = cursor === null ? 0 : Number(cursor);
      const end = start + 2;
      return json({
        items: list.slice(start, end),
        nextCursor: end < list.length ? String(end) : null,
      });
    }
    if (method === 'GET')
      return review && scenario !== 'removed' ? json(review) : json({}, 404);
    if (method === 'POST') {
      const posted = body as ReviewWrite;
      const input = { ...posted, bookingId: posted.bookingId.toLowerCase() };
      if (scenario === 'ineligible') return json({}, 422);
      if (scenario === 'too-early')
        return json(
          {
            code: 'REVIEW_NOT_YET_ALLOWED',
            message: 'You can review from 2027-01-12',
            traceId: 'synthetic',
          },
          422,
        );
      if (scenario === 'pp-unavailable') return json({}, 503);
      if (owner !== 'a') return json({}, 422);
      if (usedBookings.has(input.bookingId)) return json({}, 409);
      const next: Review = {
        ...structuredClone(sampleReview),
        ...input,
        reviewId: `e345d98b-b0ed-4a8f-bec0-${String(sequence++).padStart(12, '0')}`,
        createdAt: '2027-01-13T09:00:00Z',
        updatedAt: '2027-01-13T09:00:00Z',
      };
      if (
        Object.keys(
          validateDraft(draftFrom(next), feedbackOptions, commentPolicy),
        ).length
      )
        return json({}, 422);
      rows.set(next.reviewId, next);
      owners.set(next.reviewId, owner);
      usedBookings.add(next.bookingId);
      if (scenario === 'lost-write')
        throw new Error('Synthetic response loss after commit');
      return json(next, 201);
    }
    if (!review || scenario === 'removed') return json({}, 404);
    if (method === 'DELETE') {
      rows.delete(review.reviewId);
      if (scenario === 'lost-write')
        throw new Error('Synthetic archive response loss');
      return new Response(null, { status: 204 });
    }
    const patch = body as ReviewPatch;
    const next = {
      ...review,
      ...patch,
      subratings: { ...review.subratings, ...patch.subratings },
      feedback: { ...review.feedback, ...patch.feedback },
      updatedAt: '2027-01-13T10:00:00Z',
    };
    if (
      Object.keys(
        validateDraft(draftFrom(next), feedbackOptions, commentPolicy),
      ).length
    )
      return json({}, 422);
    rows.set(next.reviewId, next);
    if (scenario === 'lost-write')
      throw new Error('Synthetic edit response loss');
    return json(next);
  };
  return {
    service: createReviewService(transport, commentPolicy),
    calls,
    eligibility: async (
      _id: string,
      signal: AbortSignal,
    ): Promise<'eligible' | 'ineligible'> => {
      signal.throwIfAborted();
      if (scenario === 'pp-unavailable' || scenario === 'unavailable')
        throw new ReviewFailure('unavailable');
      if (scenario === 'unauthorized') throw new ReviewFailure('unauthorized');
      return scenario === 'ineligible' || account !== 'a'
        ? 'ineligible'
        : 'eligible';
    },
    scenario: (value: Scenario) => {
      scenario = value;
    },
    account: (value: string) => {
      account = value;
    },
    holdNextWrite: () => {
      hold = true;
    },
    releaseWrite: () => {
      release?.();
      release = undefined;
    },
    rows,
  };
}
export const fixtureRuntime = createFixture('words-only');
