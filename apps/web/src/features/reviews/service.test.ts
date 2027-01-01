import { afterEach, expect, test, vi } from 'vitest';
import {
  bookingId,
  catalogue,
  createFixture,
  sampleReview,
} from '../../../examples/reviews/fixtures';
import { draftFrom, writeFrom } from './model';
import type { ReviewPatch, ReviewWrite } from './model';
import {
  createReviewService,
  decodeOptions,
  decodeReview,
  failureKind,
  mergeReviews,
  object,
  ReviewFailure,
} from './service';
import type { ReviewTransport } from './service';
const signal = () => new AbortController().signal;
const json = (v: unknown, status = 200) =>
  new Response(JSON.stringify(v), {
    status,
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
  });
const input = () => writeFrom(bookingId, draftFrom(sampleReview));
afterEach(() => vi.useRealTimers());

test('decodes the pinned early-review refusal without exposing arbitrary server data', async () => {
  const transport = vi.fn<ReviewTransport>(async () =>
    json(
      {
        code: 'REVIEW_NOT_YET_ALLOWED',
        message: 'You can review from 2027-01-12',
        traceId: 'private-trace',
        customerId: 'private-owner',
      },
      422,
    ),
  );
  await expect(
    createReviewService(transport).create(input(), signal()),
  ).rejects.toMatchObject({
    kind: 'not-yet-allowed',
    eligibleFrom: '2027-01-12',
    message: 'not-yet-allowed',
  });
  expect(transport).toHaveBeenCalledOnce();
});

test.each([
  'You can review from 2027-02-29',
  'You can review from 2027-01-12 trailing private data',
  '<img src=x onerror=alert(1)>',
  '',
  null,
])(
  'keeps recognized timing failures safe when the date message is invalid: %s',
  async (message) => {
    const s = createReviewService(async () =>
      json({ code: 'REVIEW_NOT_YET_ALLOWED', message }, 422),
    );
    await expect(s.create(input(), signal())).rejects.toMatchObject({
      kind: 'not-yet-allowed',
      eligibleFrom: undefined,
      message: 'not-yet-allowed',
    });
  },
);

test.each([
  {},
  null,
  [],
  { code: 'OTHER_RULE', message: 'You can review from 2027-01-12' },
])(
  'retains generic validation for an unrecognized create refusal: %j',
  async (value) => {
    const s = createReviewService(async () => json(value, 422));
    await expect(s.create(input(), signal())).rejects.toMatchObject({
      kind: 'validation',
      eligibleFrom: undefined,
    });
  },
);

test('timing metadata requires the JSON error media type and create operation', async () => {
  const body = JSON.stringify({
    code: 'REVIEW_NOT_YET_ALLOWED',
    message: 'You can review from 2028-02-29',
  });
  for (const response of [
    new Response(body, { status: 422 }),
    new Response('{', {
      status: 422,
      headers: { 'Content-Type': 'application/json' },
    }),
  ]) {
    await expect(
      createReviewService(async () => response).create(input(), signal()),
    ).rejects.toMatchObject({ kind: 'validation' });
  }
  const s = createReviewService(async () => json(JSON.parse(body), 422));
  await expect(
    s.update(sampleReview.reviewId, { comment: 'Edit' }, signal()),
  ).rejects.toMatchObject({ kind: 'validation' });
  await expect(s.create(input(), signal())).rejects.toMatchObject({
    kind: 'not-yet-allowed',
    eligibleFrom: '2028-02-29',
  });
});

test('accepts Java UUID receipts for mixed-case CP order and review links without changing provider IDs', async () => {
  const receipt = {
    ...sampleReview,
    providerId: sampleReview.providerId.toUpperCase(),
  };
  const transport = vi.fn<ReviewTransport>(async (_path, init) =>
    json(receipt, init.method === 'POST' ? 201 : 200),
  );
  const service = createReviewService(transport);
  await expect(
    service.get(sampleReview.reviewId.toUpperCase(), signal()),
  ).resolves.toEqual(receipt);
  await expect(
    service.update(
      sampleReview.reviewId.toUpperCase(),
      { comment: 'Edit' },
      signal(),
    ),
  ).resolves.toEqual(receipt);
  await expect(
    service.create(
      { ...input(), bookingId: bookingId.toUpperCase() },
      signal(),
    ),
  ).resolves.toEqual(receipt);
  expect(transport.mock.calls[0]?.[0]).toBe(
    `/api/reviews/${sampleReview.reviewId.toUpperCase()}`,
  );
  expect(JSON.parse(transport.mock.calls[2]![1].body as string).bookingId).toBe(
    bookingId.toUpperCase(),
  );
});

test('owned paging suppresses the same review UUID across letter-case variants', () => {
  expect(
    mergeReviews(
      [sampleReview],
      {
        items: [
          { ...sampleReview, reviewId: sampleReview.reviewId.toUpperCase() },
        ],
        nextCursor: null,
      },
      'two',
      [],
    ),
  ).toEqual([sampleReview]);
});

test('the fixture uses backend UUID identity for owned reads and duplicate booking writes', async () => {
  const fixture = createFixture();
  await expect(
    fixture.service.get(sampleReview.reviewId.toUpperCase(), signal()),
  ).resolves.toEqual(sampleReview);
  await expect(
    fixture.service.create(
      { ...input(), bookingId: bookingId.toUpperCase() },
      signal(),
    ),
  ).rejects.toMatchObject({ kind: 'conflict' });
});

test.each([null, [], 4, 'a', false])('rejects non-object %s', (v) =>
  expect(() => object(v)).toThrow(),
);
test('decodes only public review fields and handles absent optional content', () => {
  expect(
    decodeReview({ ...sampleReview, customerId: 'private', shardId: 'A' }),
  ).toEqual(sampleReview);
  expect(
    decodeReview({
      ...sampleReview,
      subratings: undefined,
      feedback: undefined,
      comment: undefined,
    }),
  ).toMatchObject({ subratings: {}, feedback: {}, comment: null });
  expect(
    decodeReview({
      ...sampleReview,
      createdAt: '2027-01-12T20:00:00.123456+00:00',
      updatedAt: '2027-01-12T20:00:00.123456+00:00',
    }).createdAt,
  ).toContain('+00:00');
});
test.each([
  { reviewId: 'bad' },
  { bookingId: 'bad' },
  { providerId: 'prv-' + sampleReview.providerId },
  { overall: 0 },
  { subratings: { service: 6 } },
  { subratings: null },
  { feedback: null },
  { feedback: { service: 'bad' } },
  { feedback: { service: ['a', 'a'] } },
  { feedback: { service: ['a', 'b', 'c'] } },
  { feedback: { service: [2] } },
  { feedback: { service: [''] } },
  { subratings: {}, feedback: { room: ['ROOM_CLEAN'] } },
  { comment: 3 },
  { createdAt: 'not a date' },
  { createdAt: '2027-02-30T00:00:00Z' },
  { createdAt: '2027-01-12T20:00:00' },
  { updatedAt: '2027-01-11T00:00:00Z' },
])('rejects malformed review %j', (patch) =>
  expect(() => decodeReview({ ...sampleReview, ...patch })).toThrow(),
);
test('validates the complete feedback catalogue and does not retain unknown extensions', () => {
  expect(decodeOptions(catalogue).service['4_5_STARS'][0]).toEqual(
    catalogue.SERVICE['4_5_STARS'][0],
  );
  const bad = structuredClone(catalogue);
  bad.ROOM['1_2_STARS'][0]!.optionCode = 'SERVICE_SLOW';
  expect(() => decodeOptions(bad)).toThrow();
});
test.each([
  {},
  { SERVICE: null },
  { ...catalogue, SERVICE: { ...catalogue.SERVICE, '3_STARS': [] } },
  {
    ...catalogue,
    SERVICE: {
      ...catalogue.SERVICE,
      '3_STARS': [
        { optionCode: 'a', label: '' },
        { optionCode: 'b', label: 'b' },
      ],
    },
  },
  { ...catalogue, SERVICE: { ...catalogue.SERVICE, '3_STARS': [null, null] } },
])('rejects malformed options %j', (v) =>
  expect(() => decodeOptions(v)).toThrow(),
);
test('merges stable review pages without duplicates and rejects cursor loops or non-progress', () => {
  const next = { ...sampleReview, reviewId: bookingId };
  expect(
    mergeReviews(
      [sampleReview],
      { items: [sampleReview, next], nextCursor: null },
      'two',
      [],
    ),
  ).toEqual([sampleReview, next]);
  for (const cursor of ['two', 'one'])
    expect(() =>
      mergeReviews([], { items: [sampleReview], nextCursor: cursor }, 'two', [
        'one',
      ]),
    ).toThrow();
  expect(() =>
    mergeReviews(
      [sampleReview],
      { items: [sampleReview], nextCursor: 'three' },
      'two',
      [],
    ),
  ).toThrow();
});
test('uses pinned operations, no-store, redirect refusal, exact success codes and minimal patch media type', async () => {
  const get = vi
    .fn<ReviewTransport>()
    .mockImplementation(async () => json(sampleReview));
  const service = createReviewService(get);
  await service.get(sampleReview.reviewId, signal());
  expect(get.mock.calls[0]).toMatchObject([
    `/api/reviews/${sampleReview.reviewId}`,
    { method: 'GET', cache: 'no-store', redirect: 'error' },
  ]);
  await service.update(
    sampleReview.reviewId,
    {
      comment: null,
      overall: 4,
      subratings: { service: 3 },
      feedback: { service: [] },
    },
    signal(),
  );
  const init = get.mock.calls[1]![1];
  expect(init.headers).toMatchObject({
    'Content-Type': 'application/merge-patch+json',
  });
  expect(JSON.parse(init.body as string)).toEqual({
    comment: null,
    overall: 4,
    subratings: { service: 3 },
    feedback: { service: [] },
  });
  get.mockResolvedValue(json({ ...sampleReview }, 201));
  await service.create(
    { ...input(), customerId: 'do not transmit' } as ReviewWrite,
    signal(),
  );
  expect(get.mock.calls[2]![0]).toBe('/api/reviews');
  expect(JSON.parse(get.mock.calls[2]![1].body as string)).not.toHaveProperty(
    'customerId',
  );
  get.mockResolvedValue(new Response(null, { status: 204 }));
  await service.archive(sampleReview.reviewId, signal());
  expect(get.mock.calls[3]![1].method).toBe('DELETE');
  get.mockResolvedValue(json(catalogue));
  await service.options(signal());
  expect(get.mock.calls[4]![0]).toBe('/api/reviews/feedback-options');
  get.mockImplementation(async () => json({ items: [], nextCursor: null }));
  await service.list('opaque/? &', signal());
  expect(get.mock.calls[5]![0]).toContain('cursor=opaque%2F%3F+%26');
  await service.list(null, signal());
});
test('strips nested identity extensions from patches and preserves omitted versus explicit null', async () => {
  const get = vi.fn<ReviewTransport>().mockResolvedValue(json(sampleReview));
  const service = createReviewService(get);
  await service.update(
    sampleReview.reviewId,
    {
      overall: 5,
      subratings: { service: 5, customerId: 'private' },
      feedback: { room: [], shard: 'private' },
    } as ReviewPatch,
    signal(),
  );
  expect(JSON.parse(get.mock.calls[0]![1].body as string)).toEqual({
    overall: 5,
    subratings: { service: 5 },
    feedback: { room: [] },
  });
});
test.each([
  {},
  { overall: null },
  { subratings: null },
  { subratings: { room: null } },
  { feedback: { room: 'bad' } },
  { feedback: { room: ['a', 'a'] } },
  { feedback: { room: [1] } },
  { feedback: { room: ['a', 'b', 'c'] } },
  { comment: 5 },
  { comment: 'a'.repeat(10001) },
  { comment: Array(1001).fill('w').join(' ') },
])('refuses malformed outgoing patch before transport %j', (patch) => {
  const transport = vi.fn<ReviewTransport>();
  const service = createReviewService(transport);
  expect(() =>
    service.update(sampleReview.reviewId, patch as ReviewPatch, signal()),
  ).toThrow();
  expect(transport).not.toHaveBeenCalled();
});
test('refuses invalid operation IDs, empty cursor and oversized outgoing content without sending', () => {
  const transport = vi.fn<ReviewTransport>();
  const s = createReviewService(transport);
  for (const call of [
    () => s.get('bad', signal()),
    () => s.update('bad', { overall: 5 }, signal()),
    () => s.archive('bad', signal()),
    () => s.create({ ...input(), bookingId: 'bad' }, signal()),
    () => s.list('', signal()),
    () => s.create({ ...input(), comment: 'x'.repeat(10001) }, signal()),
  ])
    expect(call).toThrow();
  expect(transport).not.toHaveBeenCalled();
});
test.each([
  [401, 'unauthorized'],
  [403, 'not-found'],
  [404, 'not-found'],
  [400, 'validation'],
  [409, 'conflict'],
  [422, 'validation'],
  [429, 'unavailable'],
  [503, 'unavailable'],
  [202, 'invalid'],
])(
  'maps owned read status %s to %s without displaying the response body',
  async (status, kind) => {
    const s = createReviewService(async () =>
      json({ secret: 'never display' }, Number(status)),
    );
    await expect(s.get(sampleReview.reviewId, signal())).rejects.toMatchObject({
      kind,
    });
  },
);
test('group refusal is session-wide, while unexpected 403 on an owned review remains indistinguishable from missing', async () => {
  const s = createReviewService(async () => json({}, 403));
  await expect(s.list(null, signal())).rejects.toMatchObject({
    kind: 'unauthorized',
  });
  await expect(
    s.update(sampleReview.reviewId, { overall: 4 }, signal()),
  ).rejects.toMatchObject({ kind: 'unauthorized' });
});
test('create and edit treat 413 as a definite refusal even with a proxy error page', async () => {
  const transport = vi
    .fn<ReviewTransport>()
    .mockResolvedValueOnce(json({ code: 'PAYLOAD_TOO_LARGE' }, 413))
    .mockResolvedValueOnce(
      new Response('<html>Too large</html>', { status: 413 }),
    );
  const service = createReviewService(transport);
  await expect(service.create(input(), signal())).rejects.toMatchObject({
    kind: 'too-large',
  });
  await expect(
    service.update(sampleReview.reviewId, { comment: 'Shorten me' }, signal()),
  ).rejects.toMatchObject({ kind: 'too-large' });
  expect(transport).toHaveBeenCalledTimes(2);
});

test('an empty 415 is a definitive refusal on both review writes', async () => {
  const transport = vi.fn<ReviewTransport>(
    async () => new Response(null, { status: 415 }),
  );
  const client = createReviewService(transport);
  await expect(client.create(input(), signal())).rejects.toMatchObject({
    kind: 'unsupported-encoding',
  });
  await expect(
    client.update(sampleReview.reviewId, { comment: 'edit' }, signal()),
  ).rejects.toMatchObject({ kind: 'unsupported-encoding' });
  expect(transport).toHaveBeenCalledTimes(2);
});
test('typed gateway rate limiting means no write was dispatched, with no automatic retry', async () => {
  const transport = vi.fn<ReviewTransport>(
    async () =>
      new Response(
        JSON.stringify({
          code: 'RATE_LIMITED',
          message: 'Wait before trying again',
          traceId: 'synthetic',
        }),
        {
          status: 429,
          headers: { 'Content-Type': 'application/json', 'Retry-After': '10' },
        },
      ),
  );
  const service = createReviewService(transport);
  await expect(service.create(input(), signal())).rejects.toMatchObject({
    kind: 'rate-limited',
  });
  await expect(
    service.update(sampleReview.reviewId, { overall: 4 }, signal()),
  ).rejects.toMatchObject({ kind: 'rate-limited' });
  await expect(
    service.archive(sampleReview.reviewId, signal()),
  ).rejects.toMatchObject({ kind: 'rate-limited' });
  expect(transport).toHaveBeenCalledTimes(3);
});
test('typed generic 503 is uncertain for every mutation and never retried', async () => {
  const transport = vi.fn<ReviewTransport>(async () =>
    json(
      {
        code: 'SERVICE_UNAVAILABLE',
        message: 'Reviews did not answer in time',
        traceId: 'synthetic',
      },
      503,
    ),
  );
  const service = createReviewService(transport);
  await expect(service.create(input(), signal())).rejects.toMatchObject({
    kind: 'uncertain',
  });
  await expect(
    service.update(sampleReview.reviewId, { overall: 4 }, signal()),
  ).rejects.toMatchObject({ kind: 'uncertain' });
  await expect(
    service.archive(sampleReview.reviewId, signal()),
  ).rejects.toMatchObject({ kind: 'uncertain' });
  expect(transport).toHaveBeenCalledTimes(3);
});
test('only typed eligibility 503 is a known create refusal, never retried', async () => {
  const transport = vi.fn<ReviewTransport>(async () =>
    json(
      {
        code: 'REVIEW_ELIGIBILITY_UNAVAILABLE',
        message:
          'Booking eligibility is temporarily unavailable. Your review was not saved.',
        traceId: 'synthetic',
      },
      503,
    ),
  );
  const service = createReviewService(transport);
  await expect(service.create(input(), signal())).rejects.toMatchObject({
    kind: 'unavailable',
  });
  expect(transport).toHaveBeenCalledOnce();
});
test.each([400, 401, 404, 409, 422])(
  'does not classify definitive mutation refusal %s as an unknown success',
  async (status) => {
    const s = createReviewService(async () => json({}, status));
    await expect(s.create(input(), signal())).rejects.not.toMatchObject({
      kind: 'uncertain',
    });
  },
);
test.each([200, 202, 429, 500, 503])(
  'treats unexpected mutation status %s as uncertain without retry',
  async (status) => {
    const transport = vi
      .fn<ReviewTransport>()
      .mockResolvedValue(json(sampleReview, status));
    await expect(
      createReviewService(transport).create(input(), signal()),
    ).rejects.toMatchObject({ kind: 'uncertain' });
    expect(transport).toHaveBeenCalledOnce();
  },
);
test('rejects unexpected redirects, wrong media, broken JSON and mismatched identities', async () => {
  const redirected = json(sampleReview);
  Object.defineProperty(redirected, 'redirected', { value: true });
  const s = createReviewService(async () => redirected);
  await expect(s.get(sampleReview.reviewId, signal())).rejects.toMatchObject({
    kind: 'invalid',
  });
  await expect(s.create(input(), signal())).rejects.toMatchObject({
    kind: 'uncertain',
  });
  for (const response of [
    new Response('<html>login</html>', {
      headers: { 'Content-Type': 'text/html' },
    }),
    new Response('{', { headers: { 'Content-Type': 'application/json' } }),
    json({ ...sampleReview, reviewId: bookingId }),
  ])
    await expect(
      createReviewService(async () => response).get(
        sampleReview.reviewId,
        signal(),
      ),
    ).rejects.toMatchObject({ kind: 'invalid' });
  await expect(
    createReviewService(async () =>
      json({ ...sampleReview, bookingId: sampleReview.reviewId }, 201),
    ).create(input(), signal()),
  ).rejects.toMatchObject({ kind: 'uncertain' });
  await expect(
    createReviewService(async () =>
      json({ ...sampleReview, reviewId: bookingId }),
    ).update(sampleReview.reviewId, { overall: 4 }, signal()),
  ).rejects.toMatchObject({ kind: 'uncertain' });
});
test.each([
  { items: 'bad', nextCursor: null },
  { items: [], nextCursor: '' },
  { items: [], nextCursor: 2 },
  { items: Array(21).fill(sampleReview), nextCursor: null },
])(
  'refuses malformed review pages %j',
  async (page) =>
    await expect(
      createReviewService(async () => json(page)).list(null, signal()),
    ).rejects.toMatchObject({ kind: 'invalid' }),
);
test('network failures and malformed mutation receipts stay uncertain; reads stay retryable', async () => {
  const s = createReviewService(async () => {
    throw new Error('private technical failure');
  });
  await expect(s.create(input(), signal())).rejects.toMatchObject({
    kind: 'uncertain',
  });
  await expect(s.list(null, signal())).rejects.toMatchObject({
    kind: 'unavailable',
  });
  for (const response of [
    new Response('{', {
      status: 201,
      headers: { 'Content-Type': 'application/json' },
    }),
    new Response('{}', { status: 201 }),
    json({}, 201),
  ])
    await expect(
      createReviewService(async () => response).create(input(), signal()),
    ).rejects.toMatchObject({ kind: 'uncertain' });
  expect(failureKind(new Error())).toBe('unavailable');
  expect(failureKind(new ReviewFailure('invalid'))).toBe('invalid');
});
test.each(['read', 'write'] as const)(
  'bounds a stalled %s even when an injected transport ignores cancellation',
  async (mode) => {
    vi.useFakeTimers();
    const transport = vi
      .fn<ReviewTransport>()
      .mockImplementation(() => new Promise(() => undefined));
    const s = createReviewService(transport);
    const promise =
      mode === 'read' ? s.list(null, signal()) : s.create(input(), signal());
    const assertion = expect(promise).rejects.toMatchObject({
      kind: mode === 'read' ? 'unavailable' : 'uncertain',
    });
    await vi.advanceTimersByTimeAsync(10000);
    await assertion;
    expect(transport.mock.calls[0]![1].signal.aborted).toBe(true);
  },
);
test('never sends an already-aborted operation and discards a reply after in-flight abort', async () => {
  const controller = new AbortController();
  controller.abort();
  const transport = vi
    .fn<ReviewTransport>()
    .mockResolvedValue(json(sampleReview));
  await expect(
    createReviewService(transport).get(
      sampleReview.reviewId,
      controller.signal,
    ),
  ).rejects.toMatchObject({ kind: 'unavailable' });
  expect(transport).not.toHaveBeenCalled();
  const active = new AbortController();
  let resolve!: (r: Response) => void;
  const s = createReviewService(
    () =>
      new Promise((r) => {
        resolve = r;
      }),
  );
  const request = s.get(sampleReview.reviewId, active.signal);
  const assertion = expect(request).rejects.toMatchObject({
    kind: 'unavailable',
  });
  active.abort();
  resolve(json(sampleReview));
  await assertion;
});
test('synthetic service round trip covers create, partial edit, archive and duplicate-after-archive policy', async () => {
  const f = createFixture();
  const created = await f.service.create(
    { ...input(), bookingId: sampleReview.reviewId },
    signal(),
  );
  expect(created.overall).toBe(5);
  const changed = await f.service.update(
    created.reviewId,
    { comment: null },
    signal(),
  );
  expect(changed.comment).toBeNull();
  await f.service.archive(created.reviewId, signal());
  await expect(f.service.get(created.reviewId, signal())).rejects.toMatchObject(
    { kind: 'not-found' },
  );
  await expect(
    f.service.create(
      { ...input(), bookingId: sampleReview.reviewId },
      signal(),
    ),
  ).rejects.toMatchObject({ kind: 'conflict' });
});

test('the pinned client reads long saved feedback while keeping the pinned write limit', async () => {
  const comment = Array(1000).fill('accommodation').join(' ');
  const transport = vi.fn<ReviewTransport>(async () =>
    json({ ...sampleReview, comment }),
  );
  const service = createReviewService(transport);
  expect(() => service.create({ ...input(), comment }, signal())).toThrow();
  expect(() =>
    service.update(sampleReview.reviewId, { comment }, signal()),
  ).toThrow();
  expect(transport).not.toHaveBeenCalled();
  await expect(
    service.get(sampleReview.reviewId, signal()),
  ).resolves.toMatchObject({ comment });
  await expect(
    service.update(sampleReview.reviewId, { overall: 4 }, signal()),
  ).resolves.toMatchObject({ comment });
  expect(JSON.parse(transport.mock.calls[1]![1].body as string)).toEqual({
    overall: 4,
  });
});

test.each([
  'đẹp\tclean\n'.repeat(499) + 'quiet-room\u00a0東京',
  '静かな宿でした',
])('uses Unicode White_Space to count proposed comments', async (comment) => {
  const fixture = createFixture('words-only');
  const review = await fixture.service.update(
    sampleReview.reviewId,
    { comment },
    signal(),
  );
  expect(review.comment).toBe(comment);
  const overLimit = 'đẹp\tclean\n'.repeat(499) + 'quiet-room\u00a0東京 extra';
  expect(() =>
    fixture.service.update(
      sampleReview.reviewId,
      { comment: overLimit },
      signal(),
    ),
  ).toThrow();
});
