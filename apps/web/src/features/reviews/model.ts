export const categories = ['service', 'friendliness', 'room'] as const;
export type Category = (typeof categories)[number];
export const bands = ['1_2_STARS', '3_STARS', '4_5_STARS'] as const;
export type Band = (typeof bands)[number];
export type FeedbackOptions = Record<
  Category,
  Record<Band, { optionCode: string; label: string }[]>
>;
export type Scores = Partial<Record<Category, number>>;
export type Feedback = Partial<Record<Category, string[]>>;
export type Review = {
  reviewId: string;
  bookingId: string;
  providerId: string;
  overall: number;
  subratings: Scores;
  feedback: Feedback;
  comment: string | null;
  createdAt: string;
  updatedAt: string;
};
export type Draft = {
  overall: number | '';
  subratings: Scores;
  feedback: Feedback;
  comment: string;
};
export type ReviewWrite = Omit<Draft, 'overall' | 'comment'> & {
  overall: number;
  bookingId: string;
  comment: string | null;
};
export type ReviewPatch = {
  overall?: number;
  subratings?: Scores;
  feedback?: Feedback;
  comment?: string | null;
};
export const isId = (value: unknown): value is string =>
  typeof value === 'string' &&
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value);
// CP order/review UUIDs have the same identity in either hex case. Preserve wire values.
export const sameUuid = (left: unknown, right: unknown): boolean =>
  isId(left) && isId(right) && left.toLowerCase() === right.toLowerCase();
export const isScore = (value: unknown): value is number =>
  typeof value === 'number' &&
  Number.isInteger(value) &&
  value >= 1 &&
  value <= 5;
export const band = (score: number): Band =>
  score <= 2 ? '1_2_STARS' : score === 3 ? '3_STARS' : '4_5_STARS';
export const emptyDraft = (): Draft => ({
  overall: '',
  subratings: {},
  feedback: {},
  comment: '',
});
export function draftFrom(review: Review): Draft {
  return {
    overall: review.overall,
    subratings: { ...review.subratings },
    feedback: Object.fromEntries(
      categories.map((c) => [c, [...(review.feedback[c] ?? [])]]),
    ),
    comment: review.comment ?? '',
  };
}
/** Adopt acknowledged fields while retaining local edits, including score/feedback pairs. */
export function rebaseDraft(
  previous: Review,
  next: Review,
  draft: Draft,
): Draft {
  const before = draftFrom(previous);
  const result = draftFrom(next);
  if (draft.overall !== before.overall) result.overall = draft.overall;
  if (draft.comment !== before.comment) result.comment = draft.comment;
  for (const c of categories) {
    if (
      draft.subratings[c] !== before.subratings[c] ||
      (draft.feedback[c] ?? []).length !== (before.feedback[c] ?? []).length ||
      (draft.feedback[c] ?? []).some(
        (code) => !(before.feedback[c] ?? []).includes(code),
      )
    ) {
      if (draft.subratings[c] === undefined) delete result.subratings[c];
      else result.subratings[c] = draft.subratings[c];
      result.feedback[c] = [...(draft.feedback[c] ?? [])];
    }
  }
  return result;
}
export const commentSize = (text: string) => ({
  characters: Array.from(text).length,
  words: text.match(/[^\p{White_Space}]+/gu)?.length ?? 0,
});
export type ReviewCommentPolicy = 'pinned' | 'words-only';

export function commentError(text: string, policy: ReviewCommentPolicy) {
  const size = commentSize(text);
  if (policy === 'pinned' && (size.words > 1000 || size.characters > 10000))
    return 'Use at most 1,000 words and 10,000 characters.';
  return size.words > 1000 ? 'Use at most 1,000 words.' : undefined;
}

export function validateDraft(
  draft: Draft,
  options: FeedbackOptions,
  commentPolicy: ReviewCommentPolicy = 'pinned',
): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!isScore(draft.overall))
    errors.overall = 'Choose an Overall score from 1 to 5.';
  for (const c of categories) {
    const score = draft.subratings[c];
    if (score !== undefined && !isScore(score))
      errors[c] = 'Choose a score from 1 to 5.';
    const codes = draft.feedback[c] ?? [];
    if (
      codes.length > 2 ||
      new Set(codes).size !== codes.length ||
      codes.some(
        (code) =>
          score === undefined ||
          !isScore(score) ||
          !options[c][band(score)].some((option) => option.optionCode === code),
      )
    )
      errors[c] = 'Choose up to two feedback options matching this score.';
  }
  const comment = commentError(draft.comment, commentPolicy);
  if (comment) errors.comment = comment;
  return errors;
}
export function changeScore(
  draft: Draft,
  category: Category,
  score: number | undefined,
): Draft {
  const previous = draft.subratings[category];
  const subratings = { ...draft.subratings };
  if (score === undefined) delete subratings[category];
  else subratings[category] = score;
  const clear =
    score === undefined ||
    previous === undefined ||
    band(previous) !== band(score);
  return {
    ...draft,
    subratings,
    feedback: {
      ...draft.feedback,
      [category]: clear ? [] : [...(draft.feedback[category] ?? [])],
    },
  };
}
export function writeFrom(bookingId: string, draft: Draft): ReviewWrite {
  if (!isId(bookingId) || !isScore(draft.overall))
    throw new Error('Invalid review identity or score');
  return {
    bookingId,
    overall: draft.overall,
    subratings: { ...draft.subratings },
    feedback: Object.fromEntries(
      categories.map((c) => [c, [...(draft.feedback[c] ?? [])]]),
    ),
    comment: draft.comment === '' ? null : draft.comment,
  };
}
// Merge-patch only the fields the customer changed. Never resend stale untouched categories.
export function patchFrom(original: Review, draft: Draft): ReviewPatch {
  const patch: ReviewPatch = {};
  if (draft.overall !== original.overall && isScore(draft.overall))
    patch.overall = draft.overall;
  for (const c of categories) {
    const next = draft.subratings[c];
    const old = original.subratings[c];
    if (next === undefined && old !== undefined)
      throw new Error('The pinned patch cannot remove a saved category score');
    if (next !== old) (patch.subratings ??= {})[c] = next;
    const codes = draft.feedback[c] ?? [];
    const previous = original.feedback[c] ?? [];
    const changedBand =
      next !== undefined && (old === undefined || band(next) !== band(old));
    if (
      changedBand ||
      codes.length !== previous.length ||
      codes.some((code) => !previous.includes(code))
    )
      (patch.feedback ??= {})[c] = [...codes];
  }
  if (draft.comment !== (original.comment ?? ''))
    patch.comment = draft.comment === '' ? null : draft.comment;
  return patch;
}
