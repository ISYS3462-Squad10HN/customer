import { expect, test } from 'vitest';
import {
  band,
  changeScore,
  commentSize,
  draftFrom,
  emptyDraft,
  isId,
  isScore,
  patchFrom,
  rebaseDraft,
  validateDraft,
  writeFrom,
} from './model';
import {
  bookingId,
  feedbackOptions,
  sampleReview,
} from '../../../examples/reviews/fixtures';

test('acknowledged rebase adopts untouched fields and preserves local score/feedback pairs', () => {
  const original = {
    ...sampleReview,
    subratings: { service: 5, room: 3 },
    feedback: { service: ['OLD'] },
  };
  const next = {
    ...original,
    overall: 2,
    comment: 'Server',
    subratings: { service: 2, room: 4 },
    feedback: { service: ['NEW'] },
  };
  expect(rebaseDraft(original, next, draftFrom(original))).toEqual(
    draftFrom(next),
  );
  const draft = {
    ...draftFrom(original),
    overall: 4,
    comment: 'Local',
    subratings: { room: 1 },
    feedback: { room: ['LOCAL'] },
  };
  const result = rebaseDraft(original, next, draft);
  expect(result.overall).toBe(4);
  expect(result.comment).toBe('Local');
  expect(result.subratings).toEqual({ room: 1 });
  expect(result.feedback.room).toEqual(['LOCAL']);
});

test.each([0, 6, -1, 1.2, NaN, Infinity, '5', null])(
  'rejects invalid score %s',
  (score) => expect(isScore(score)).toBe(false),
);
test.each([1, 2, 3, 4, 5])('accepts independent score %s', (score) =>
  expect(isScore(score)).toBe(true),
);
test.each([
  [1, '1_2_STARS'],
  [2, '1_2_STARS'],
  [3, '3_STARS'],
  [4, '4_5_STARS'],
  [5, '4_5_STARS'],
])('maps score %s to band %s', (score, b) =>
  expect(band(Number(score))).toBe(b),
);
test('validates identity syntax without accepting prefixes, extra paths or whitespace', () => {
  expect(isId(bookingId)).toBe(true);
  for (const id of [
    'prv-' + bookingId,
    bookingId + '/',
    bookingId + ' ',
    undefined,
    12,
  ])
    expect(isId(id)).toBe(false);
});
test('Overall is required and independent of the optional subcategory averages', () => {
  const draft = emptyDraft();
  expect(validateDraft(draft, feedbackOptions).overall).toBeDefined();
  draft.overall = 2;
  draft.subratings = { service: 5, friendliness: 5, room: 5 };
  expect(validateDraft(draft, feedbackOptions)).toEqual({});
  expect(writeFrom(bookingId, draft).overall).toBe(2);
});
test('supports zero, one and both feedback options, rejects duplicates, excess and wrong bands', () => {
  const d = draftFrom(sampleReview);
  for (const codes of [
    [],
    ['SERVICE_FOOD_DELICIOUS'],
    ['SERVICE_FOOD_DELICIOUS', 'SERVICE_CONVENIENT'],
  ]) {
    d.feedback.service = codes;
    expect(validateDraft(d, feedbackOptions)).toEqual({});
  }
  for (const codes of [
    ['SERVICE_SLOW'],
    ['SERVICE_CONVENIENT', 'SERVICE_CONVENIENT'],
    ['a', 'b', 'c'],
  ]) {
    d.feedback.service = codes;
    expect(validateDraft(d, feedbackOptions).service).toBeDefined();
  }
  d.subratings.service = undefined;
  d.feedback.service = ['SERVICE_CONVENIENT'];
  expect(validateDraft(d, feedbackOptions).service).toBeDefined();
  d.subratings.room = 9;
  expect(validateDraft(d, feedbackOptions).room).toBeDefined();
});
test('clears incompatible feedback only when a score band changes or the score is removed', () => {
  const original = draftFrom(sampleReview);
  expect(changeScore(original, 'service', 4).feedback.service).toEqual([
    'SERVICE_FOOD_DELICIOUS',
  ]);
  expect(changeScore(original, 'service', 3).feedback.service).toEqual([]);
  expect(
    changeScore(original, 'service', undefined).subratings,
  ).not.toHaveProperty('service');
  expect(changeScore(emptyDraft(), 'room', 5).feedback.room).toEqual([]);
  expect(original.subratings.service).toBe(5);
});
test('counts Unicode whitespace words and Unicode code points with exact limits', () => {
  expect(commentSize('a\u00a0b\u2003c\n😀')).toEqual({
    words: 4,
    characters: 7,
  });
  const d = { ...emptyDraft(), overall: 5 as const };
  d.comment = '😀'.repeat(10000);
  expect(validateDraft(d, feedbackOptions)).toEqual({});
  d.comment += '😀';
  expect(validateDraft(d, feedbackOptions).comment).toBeDefined();
  d.comment = Array(1000).fill('word').join('\u00a0');
  expect(validateDraft(d, feedbackOptions)).toEqual({});
  d.comment += ' extra';
  expect(validateDraft(d, feedbackOptions).comment).toBeDefined();
  expect(commentSize('')).toEqual({ words: 0, characters: 0 });
});
test('write commands use only review content and immutable booking ID', () => {
  const d = { ...emptyDraft(), overall: 5 as const };
  expect(writeFrom(bookingId, d)).toEqual({
    bookingId,
    overall: 5,
    subratings: {},
    feedback: { service: [], friendliness: [], room: [] },
    comment: null,
  });
  expect(() => writeFrom('invalid', d)).toThrow();
  expect(() => writeFrom(bookingId, emptyDraft())).toThrow();
});
test('patches preserve untouched concurrent categories and explicitly clear feedback when changing bands', () => {
  const d = draftFrom(sampleReview);
  d.comment = 'Changed';
  expect(patchFrom(sampleReview, d)).toEqual({ comment: 'Changed' });
  d.comment = '';
  d.overall = 3;
  d.subratings.service = 2;
  d.feedback.service = [];
  expect(patchFrom(sampleReview, d)).toEqual({
    comment: null,
    overall: 3,
    subratings: { service: 2 },
    feedback: { service: [] },
  });
  const blank = {
    ...sampleReview,
    subratings: {},
    feedback: {},
    comment: null,
  };
  const changed = draftFrom(blank);
  changed.subratings.room = 5;
  expect(patchFrom(blank, changed)).toEqual({
    subratings: { room: 5 },
    feedback: { room: [] },
  });
  expect(patchFrom(blank, draftFrom(blank))).toEqual({});
});
test('cannot remove an existing score using unsupported null patch semantics', () => {
  const d = draftFrom(sampleReview);
  delete d.subratings.room;
  expect(() => patchFrom(sampleReview, d)).toThrow();
});
test('feedback edit comparisons are order independent and draft arrays are detached', () => {
  const d = draftFrom(sampleReview);
  d.feedback.service?.push('SERVICE_CONVENIENT');
  expect(sampleReview.feedback.service).toEqual(['SERVICE_FOOD_DELICIOUS']);
  expect(patchFrom(sampleReview, d).feedback?.service).toHaveLength(2);
  const original = {
    ...sampleReview,
    feedback: { service: ['SERVICE_CONVENIENT', 'SERVICE_FOOD_DELICIOUS'] },
  };
  const reverse = draftFrom(original);
  reverse.feedback.service?.reverse();
  expect(patchFrom(original, reverse)).toEqual({});
  reverse.feedback.service = ['SERVICE_CONVENIENT', 'different'];
  expect(patchFrom(original, reverse).feedback?.service).toContain('different');
});
