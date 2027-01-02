import {
  Children,
  isValidElement,
  useCallback,
  useContext,
  useEffect,
  useId,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import type { ReactElement, ReactNode } from 'react';
import { beforeEach, expect, test, vi } from 'vitest';
import {
  bookingId,
  createFixture,
  eligibleBooking,
  feedbackOptions,
  reviewId,
  sampleReview,
} from '../../../examples/reviews/fixtures';
import { ArchiveReview, ReviewForm, ReviewLink } from './components';
import { ReviewsList, ReviewsRoute } from './pages';
import {
  ReviewsProvider,
  ReviewMutations,
  useReviewRead,
  useReviews,
} from './runtime';
import { useReviewAction } from './useReviewAction';
import { ReviewChanges } from './reviewChanges';
import { ReviewFailure } from './service';

vi.mock('../../shared/headless/useOnline', () => ({ useOnline: () => true }));
vi.mock('react', async (original) => ({
  ...(await original<typeof import('react')>()),
  useCallback: vi.fn(),
  useContext: vi.fn(),
  useEffect: vi.fn(),
  useId: vi.fn(),
  useLayoutEffect: vi.fn(),
  useMemo: vi.fn(),
  useRef: vi.fn(),
  useState: vi.fn(),
  useSyncExternalStore: vi.fn(),
}));
vi.mock('./runtime', async (original) => {
  const actual = await original<typeof import('./runtime')>();
  return { ...actual, useReviewRead: vi.fn(actual.useReviewRead) };
});
const actual = await vi.importActual<typeof import('./runtime')>('./runtime');
const fake = () => ({
  service: createFixture().service,
  eligibility: vi.fn(async () => 'eligible' as const),
  sessionKey: 'login-a',
  mutations: new ReviewMutations(),
  changes: new ReviewChanges(),
  publishChange: vi.fn(),
  refused: false,
  refuse: vi.fn(),
  notice: '',
  announce: vi.fn(),
  onUnauthorized: vi.fn(),
});
let runtime = fake();
type View = ReactElement<Record<string, unknown>>;
const elements = (node: ReactNode): View[] =>
  Children.toArray(node).flatMap((child) =>
    isValidElement<Record<string, unknown>>(child)
      ? [child, ...elements(child.props.children as ReactNode)]
      : [],
  );
const named = (node: ReactNode, name: string) => {
  const e = elements(node).find((child) =>
    typeof child.type === 'string'
      ? child.type === name
      : typeof child.type === 'function' && child.type.name === name,
  );
  if (!e) throw new Error('Missing ' + name);
  return e;
};
const where = (node: ReactNode, test: (e: View) => boolean) => {
  const e = elements(node).find(test);
  if (!e) throw new Error('Missing control');
  return e;
};
const invoke = (e: View) =>
  (e.type as (props: Record<string, unknown>) => ReactNode)(e.props);
const call = (e: View, key: string, ...args: unknown[]) =>
  (e.props[key] as (...args: unknown[]) => unknown)(...args);
const bind = (e: View, target: unknown) => {
  (e.props.ref as { current: unknown }).current = target;
};
const depsEqual = (
  a: readonly unknown[] | undefined,
  b: readonly unknown[] | undefined,
) =>
  !!a && !!b && a.length === b.length && a.every((v, i) => Object.is(v, b[i]));
// Hook lifecycle/callback scheduling only; real DOM focus/dialog/history have browser evidence.
function driver(render: () => unknown) {
  const slots: unknown[] = [];
  let index = 0;
  let pending: Array<() => void> = [];
  const cleanups = new Map<number, () => void>();
  function effect(fn: () => void | (() => void), deps?: readonly unknown[]) {
    const slot = index++;
    const old = slots[slot] as readonly unknown[] | undefined;
    if (!depsEqual(old, deps)) {
      slots[slot] = deps;
      pending.push(() => {
        cleanups.get(slot)?.();
        const cleanup = fn();
        if (cleanup) cleanups.set(slot, cleanup);
      });
    }
  }
  function memo(fn: () => unknown, deps?: readonly unknown[]) {
    const slot = index++;
    const old = slots[slot] as
      { deps?: readonly unknown[]; value: unknown } | undefined;
    if (!old || !depsEqual(old.deps, deps)) slots[slot] = { deps, value: fn() };
    return (slots[slot] as { value: unknown }).value;
  }
  return {
    render() {
      index = 0;
      pending = [];
      vi.mocked(useState).mockImplementation((initial?: unknown) => {
        const slot = index++;
        if (!(slot in slots))
          slots[slot] = typeof initial === 'function' ? initial() : initial;
        return [
          slots[slot],
          (next: unknown) => {
            slots[slot] = typeof next === 'function' ? next(slots[slot]) : next;
          },
        ] as ReturnType<typeof useState>;
      });
      vi.mocked(useRef).mockImplementation((initial: unknown) => {
        const slot = index++;
        if (!(slot in slots)) slots[slot] = { current: initial };
        return slots[slot] as ReturnType<typeof useRef>;
      });
      vi.mocked(useMemo).mockImplementation(memo);
      vi.mocked(useCallback).mockImplementation(
        (fn, deps) => memo(() => fn, deps) as typeof fn,
      );
      vi.mocked(useEffect).mockImplementation(effect);
      vi.mocked(useLayoutEffect).mockImplementation(effect);
      return render();
    },
    flush() {
      pending.forEach((fn) => fn());
      pending = [];
    },
    unmount() {
      cleanups.forEach((fn) => fn());
    },
  };
}
beforeEach(() => {
  vi.clearAllMocks();
  runtime = fake();
  vi.mocked(useContext).mockReturnValue(runtime);
  vi.mocked(useId).mockReturnValue('review-test');
  vi.mocked(useSyncExternalStore).mockImplementation((_subscribe, snapshot) =>
    snapshot(),
  );
  vi.mocked(useReviewRead).mockImplementation(actual.useReviewRead);
});
const tick = () => new Promise((resolve) => setTimeout(resolve, 0));

test('the provider resets all review state on identity, service or eligibility binding changes', () => {
  const props = { ...runtime, children: 'content' };
  const app = driver(() => ReviewsProvider(props));
  const first = app.render() as View;
  expect(first.key).toBe('0');
  props.sessionKey = 'login-b';
  expect((app.render() as View).key).toBe('1');
  props.service = createFixture().service;
  expect((app.render() as View).key).toBe('2');
  props.eligibility = vi.fn(async () => 'eligible' as const);
  expect((app.render() as View).key).toBe('3');
  const child = driver(() => invoke(first));
  let view = child.render() as View;
  child.flush();
  const value = view.props.value as typeof runtime;
  value.refuse();
  view = child.render() as View;
  expect((view.props.value as typeof runtime).refused).toBe(true);
  expect(props.onUnauthorized).toHaveBeenCalledOnce();
  child.unmount();
});
test('missing provider fails explicitly rather than executing an unbound request', () => {
  vi.mocked(useContext).mockReturnValue(null);
  expect(useReviews).toThrow('ReviewsProvider');
});
test('reads retain no previous value when load identity changes and suppress aborted late replies', async () => {
  let resolve!: (value: string) => void;
  let oldSignal!: AbortSignal;
  let load = (signal: AbortSignal) => {
    oldSignal = signal;
    return new Promise<string>((r) => {
      resolve = r;
    });
  };
  const app = driver(() => useReviewRead(load));
  app.render();
  app.flush();
  await tick();
  load = async () => 'new account';
  app.render();
  app.flush();
  await tick();
  expect(oldSignal.aborted).toBe(true);
  resolve('PRIVATE OLD ACCOUNT');
  await tick();
  const result = app.render() as ReturnType<typeof useReviewRead<string>>;
  expect(result.value).toBe('new account');
  app.unmount();
});
test('read retry stays scoped and failed or synchronously throwing sources never become an empty result', async () => {
  let attempt = 0;
  const load = vi.fn(async () => {
    if (attempt++ === 0) throw new ReviewFailure('unavailable');
    return 7;
  });
  const app = driver(() => useReviewRead(load));
  app.render();
  app.flush();
  await tick();
  let result = app.render() as ReturnType<typeof useReviewRead<number>>;
  expect(result.error).toBe('unavailable');
  expect(result.value).toBeUndefined();
  result.retry();
  app.render();
  app.flush();
  await tick();
  result = app.render() as typeof result;
  expect(result.value).toBe(7);
  app.unmount();
  const throwing = () => {
    throw new Error('outage');
  };
  const thrown = driver(() => useReviewRead<number>(throwing));
  thrown.render();
  thrown.flush();
  await tick();
  expect((thrown.render() as typeof result).error).toBe('unavailable');
  thrown.unmount();
});
test('a stalled eligibility or custom read becomes retryable rather than checking forever', async () => {
  vi.useFakeTimers();
  try {
    let signal!: AbortSignal;
    const load = (active: AbortSignal) => {
      signal = active;
      return new Promise<string>(() => undefined);
    };
    const app = driver(() => useReviewRead(load));
    app.render();
    app.flush();
    await vi.advanceTimersByTimeAsync(10000);
    expect(signal.aborted).toBe(true);
    expect(
      (app.render() as ReturnType<typeof useReviewRead<string>>).error,
    ).toBe('unavailable');
    app.unmount();
  } finally {
    vi.useRealTimers();
  }
});
test('read auth refusal clears the review boundary; unmounted reads do not start or report failures', async () => {
  const app = driver(() =>
    useReviewRead(async () => {
      throw new ReviewFailure('unauthorized');
    }),
  );
  app.render();
  app.flush();
  await tick();
  expect(runtime.refuse).toHaveBeenCalledOnce();
  app.unmount();
  runtime.refuse.mockClear();
  const load = vi.fn(async () => {
    throw new ReviewFailure('unauthorized');
  });
  const gone = driver(() => useReviewRead(load));
  gone.render();
  gone.flush();
  gone.unmount();
  await tick();
  expect(load).not.toHaveBeenCalled();
  expect(runtime.refuse).not.toHaveBeenCalled();
});
test('mutation callbacks suppress double activation, announce once and never navigate after unmount', async () => {
  const app = driver(() => useReviewAction('review:a'));
  let state = app.render() as ReturnType<typeof useReviewAction>;
  app.flush();
  let finish!: (n: number) => void;
  const write = vi.fn(
    () =>
      new Promise<number>((r) => {
        finish = r;
      }),
  );
  const next = vi.fn();
  const first = state.run(write, 'Saved.', next);
  await state.run(write, 'Saved.', next);
  expect(write).toHaveBeenCalledOnce();
  finish(9);
  await first;
  expect(next).toHaveBeenCalledWith(9);
  expect(runtime.announce).toHaveBeenCalledWith('Saved.');
  state = app.render() as typeof state;
  const pending = state.run(write, 'Saved.', next);
  app.unmount();
  finish(10);
  await pending;
  expect(next).toHaveBeenCalledTimes(1);
});
test('mutation auth refusal and lost receipts are surfaced without raw technical details', async () => {
  const app = driver(() => useReviewAction('review:a'));
  let state = app.render() as ReturnType<typeof useReviewAction>;
  app.flush();
  await state.run(
    async () => {
      throw new ReviewFailure('unauthorized');
    },
    'Saved.',
    vi.fn(),
  );
  expect(runtime.refuse).toHaveBeenCalledOnce();
  expect((app.render() as typeof state).error).toBe('unauthorized');
  state = app.render() as typeof state;
  await state.run(
    async () => {
      throw new Error('private SQL error');
    },
    'Saved.',
    vi.fn(),
  );
  expect((app.render() as typeof state).error).toBe('uncertain');
  app.unmount();
});
test('form validates, focuses error summary, clears errors on change and publishes only independent content', async () => {
  const next = vi.fn();
  runtime.service.create = vi.fn(async (input) => ({
    ...sampleReview,
    ...input,
  }));
  const app = driver(() =>
    ReviewForm({
      bookingId: eligibleBooking,
      options: feedbackOptions,
      eligibility: 'eligible',
      retryEligibility: vi.fn(),
      navigate: next,
    }),
  );
  let view = app.render() as ReactNode;
  app.flush();
  call(named(view, 'form'), 'onSubmit', { preventDefault: vi.fn() });
  view = app.render() as ReactNode;
  const summary = where(view, (e) => e.props.role === 'alert');
  const focus = { focus: vi.fn() };
  bind(summary, focus);
  app.flush();
  expect(focus.focus).toHaveBeenCalledOnce();
  call(named(view, 'select'), 'onChange', { currentTarget: { value: '4' } });
  view = app.render() as ReactNode;
  call(named(view, 'textarea'), 'onChange', {
    currentTarget: { value: 'Draft comment' },
  });
  view = app.render() as ReactNode;
  call(named(view, 'form'), 'onSubmit', { preventDefault: vi.fn() });
  await tick();
  expect(runtime.service.create).toHaveBeenCalledWith(
    expect.objectContaining({
      overall: 4,
      bookingId: eligibleBooking,
      comment: 'Draft comment',
    }),
    expect.any(AbortSignal),
  );
  expect(next).toHaveBeenCalledWith(`/account/reviews/${reviewId}`);
  app.unmount();
});
test('form band changes, option selection and clearing remain controlled by the shared primitive', () => {
  const app = driver(() =>
    ReviewForm({
      bookingId,
      options: feedbackOptions,
      eligibility: 'eligible',
      retryEligibility: vi.fn(),
      navigate: vi.fn(),
    }),
  );
  let view = app.render() as ReactNode;
  app.flush();
  let category = driver(() => invoke(named(view, 'CategoryFields')));
  let fields = category.render() as ReactNode;
  call(named(fields, 'select'), 'onChange', { currentTarget: { value: '5' } });
  view = app.render() as ReactNode;
  category = driver(() => invoke(named(view, 'CategoryFields')));
  fields = category.render() as ReactNode;
  call(named(fields, 'input'), 'onChange', {
    currentTarget: { checked: true },
  });
  view = app.render() as ReactNode;
  category = driver(() => invoke(named(view, 'CategoryFields')));
  fields = category.render() as ReactNode;
  expect(named(fields, 'input').props.checked).toBe(true);
  call(named(fields, 'select'), 'onChange', { currentTarget: { value: '' } });
  view = app.render() as ReactNode;
  expect(
    (named(view, 'CategoryFields').props.draft as { subratings: unknown })
      .subratings,
  ).toEqual({});
  app.unmount();
});
test('unavailable saved presets can be cleared explicitly without changing the score', () => {
  const original = {
    ...sampleReview,
    feedback: { service: ['RETIRED_OPTION'] },
  };
  const app = driver(() =>
    ReviewForm({
      bookingId,
      original,
      options: feedbackOptions,
      eligibility: 'eligible',
      retryEligibility: vi.fn(),
      navigate: vi.fn(),
    }),
  );
  const view = app.render() as ReactNode;
  const category = driver(() => invoke(named(view, 'CategoryFields')));
  const fields = category.render() as ReactNode;
  call(
    where(
      fields,
      (e) =>
        e.type === 'button' &&
        Children.toArray(e.props.children as ReactNode).join('') ===
          'Clear service feedback',
    ),
    'onClick',
  );
  const changed = named(app.render() as ReactNode, 'CategoryFields').props
    .draft as {
    feedback: { service: string[] };
    subratings: { service: number };
  };
  expect(changed.feedback.service).toEqual([]);
  expect(changed.subratings.service).toBe(5);
});
test('edit does not send a no-op patch, then sends only the changed comment', async () => {
  const next = vi.fn();
  runtime.service.update = vi.fn(async () => sampleReview);
  const app = driver(() =>
    ReviewForm({
      bookingId,
      original: sampleReview,
      options: feedbackOptions,
      eligibility: 'eligible',
      retryEligibility: vi.fn(),
      navigate: next,
    }),
  );
  let view = app.render() as ReactNode;
  app.flush();
  call(named(view, 'form'), 'onSubmit', { preventDefault: vi.fn() });
  expect(
    elements(app.render() as ReactNode).some(
      (e) => e.props.children === 'No changes to save.',
    ),
  ).toBe(true);
  expect(runtime.service.update).not.toHaveBeenCalled();
  view = app.render() as ReactNode;
  call(named(view, 'textarea'), 'onChange', {
    currentTarget: { value: 'New' },
  });
  view = app.render() as ReactNode;
  call(named(view, 'form'), 'onSubmit', { preventDefault: vi.fn() });
  await tick();
  expect(runtime.service.update).toHaveBeenCalledWith(
    reviewId,
    { comment: 'New' },
    expect.any(AbortSignal),
  );
  app.unmount();
});
test.each(['create', 'edit'])(
  'size refusal keeps the %s draft editable for an explicit retry',
  async (mode) => {
    const next = vi.fn();
    const save = vi
      .fn(async () => sampleReview)
      .mockRejectedValueOnce(new ReviewFailure('too-large'));
    if (mode === 'edit') runtime.service.update = save;
    else runtime.service.create = save;
    const app = driver(() =>
      ReviewForm({
        bookingId,
        ...(mode === 'edit' ? { original: sampleReview } : {}),
        options: feedbackOptions,
        eligibility: 'eligible',
        retryEligibility: vi.fn(),
        navigate: next,
      }),
    );
    const field = (name: string) => named(app.render() as ReactNode, name);
    app.render();
    app.flush();
    call(field('select'), 'onChange', { currentTarget: { value: '5' } });
    call(field('textarea'), 'onChange', {
      currentTarget: { value: 'My retained draft' },
    });
    call(field('form'), 'onSubmit', { preventDefault: vi.fn() });
    await tick();
    expect(field('textarea').props.value).toBe('My retained draft');
    expect(field('ReviewError').props.kind).toBe('too-large');
    expect(save).toHaveBeenCalledOnce();
    expect(next).not.toHaveBeenCalled();
    call(field('textarea'), 'onChange', {
      currentTarget: { value: 'Shorter' },
    });
    call(field('form'), 'onSubmit', { preventDefault: vi.fn() });
    await tick();
    expect(save).toHaveBeenCalledTimes(2);
    expect(next).toHaveBeenCalledOnce();
    app.unmount();
  },
);

test('ineligible or pending forms ignore submission and server validation preserves the comment', async () => {
  const props = {
    bookingId,
    options: feedbackOptions,
    eligibility: 'ineligible' as 'ineligible' | 'eligible',
    retryEligibility: vi.fn(),
    navigate: vi.fn(),
  };
  const app = driver(() => ReviewForm(props));
  let view = app.render() as ReactNode;
  app.flush();
  call(named(view, 'form'), 'onSubmit', { preventDefault: vi.fn() });
  expect(runtime.mutations.state(`booking:${bookingId}`)).toBeUndefined();
  props.eligibility = 'eligible';
  view = app.render() as ReactNode;
  call(named(view, 'select'), 'onChange', { currentTarget: { value: '5' } });
  view = app.render() as ReactNode;
  call(named(view, 'textarea'), 'onChange', {
    currentTarget: { value: 'Preserved' },
  });
  runtime.service.create = vi.fn(async () => {
    throw new ReviewFailure('validation');
  });
  view = app.render() as ReactNode;
  call(named(view, 'form'), 'onSubmit', { preventDefault: vi.fn() });
  await tick();
  view = app.render() as ReactNode;
  expect(named(view, 'textarea').props.value).toBe('Preserved');
  expect(named(view, 'ReviewError').props.kind).toBe('validation');
  app.unmount();
});
test('archive uses the shared dialog, blocks Escape while pending and navigates only after acknowledgement', async () => {
  const next = vi.fn();
  let finish!: () => void;
  runtime.service.archive = vi.fn(
    () =>
      new Promise<void>((r) => {
        finish = r;
      }),
  );
  const app = driver(() =>
    ArchiveReview({ review: sampleReview, navigate: next }),
  );
  let view = app.render() as ReactNode;
  app.flush();
  const dialog = {
    open: false,
    showModal: vi.fn(() => {
      dialog.open = true;
    }),
    close: vi.fn(() => {
      dialog.open = false;
    }),
  };
  bind(named(view, 'dialog'), dialog);
  const trigger = { focus: vi.fn() };
  call(named(view, 'button'), 'onClick', { currentTarget: trigger });
  expect(dialog.showModal).toHaveBeenCalledOnce();
  const confirm = where(
    view,
    (e) =>
      e.type === 'button' &&
      elements(e).some((c) => c.props.idle === 'Confirm removal'),
  );
  call(confirm, 'onClick');
  view = app.render() as ReactNode;
  const preventDefault = vi.fn();
  call(named(view, 'dialog'), 'onCancel', { preventDefault });
  expect(preventDefault).toHaveBeenCalledOnce();
  expect(next).not.toHaveBeenCalled();
  finish();
  await tick();
  expect(dialog.close).toHaveBeenCalledOnce();
  expect(next).toHaveBeenCalledWith('/account/reviews');
  app.unmount();
});
test('archive Escape is not prevented before a mutation starts', () => {
  const app = driver(() =>
    ArchiveReview({ review: sampleReview, navigate: vi.fn() }),
  );
  const view = app.render() as ReactNode;
  const preventDefault = vi.fn();
  call(named(view, 'dialog'), 'onCancel', { preventDefault });
  expect(preventDefault).not.toHaveBeenCalled();
});
test('links use the shared router and leave modified clicks to the browser', () => {
  const event = {
    button: 0,
    defaultPrevented: false,
    altKey: false,
    ctrlKey: true,
    metaKey: false,
    shiftKey: false,
    preventDefault: vi.fn(),
  };
  call(
    ReviewLink({ href: '/account/reviews', children: 'Reviews' }),
    'onClick',
    event,
  );
  expect(event.preventDefault).not.toHaveBeenCalled();
});

test('list callbacks preserve paging context, focus the new row, retry a read and reset to the first page', async () => {
  let page = { items: [sampleReview], nextCursor: 'two' as string | null };
  const retry = vi.fn();
  vi.mocked(useReviewRead).mockImplementation((load) => {
    void load(new AbortController().signal);
    return { loading: false, value: page, retry } as ReturnType<
      typeof useReviewRead
    >;
  });
  runtime.service.list = vi.fn(async () => page);
  const app = driver(ReviewsList);
  let view = app.render() as ReactNode;
  app.flush();
  const more = { focus: vi.fn() };
  bind(
    where(view, (e) => e.props['aria-disabled'] !== undefined),
    more,
  );
  vi.stubGlobal('document', { activeElement: more });
  call(
    where(view, (e) => e.props.children === 'Load more reviews'),
    'onClick',
  );
  page = {
    items: [sampleReview, { ...sampleReview, reviewId: bookingId }],
    nextCursor: null,
  };
  view = app.render() as ReactNode;
  const newRow = { focus: vi.fn() };
  bind(named(view, 'ul'), {
    querySelectorAll: () => [
      { getAttribute: () => `/account/reviews/${sampleReview.reviewId}` },
      { ...newRow, getAttribute: () => `/account/reviews/${bookingId}` },
    ],
  });
  app.flush();
  expect(newRow.focus).toHaveBeenCalledOnce();
  expect(runtime.service.list).toHaveBeenCalledWith(
    'two',
    expect.any(AbortSignal),
  );
  const heading = { focus: vi.fn() };
  bind(named(view, 'h1'), heading);
  call(
    where(view, (e) => e.props.children === 'Refresh reviews'),
    'onClick',
  );
  view = app.render() as ReactNode;
  expect(heading.focus).toHaveBeenCalledOnce();
  app.unmount();
  vi.unstubAllGlobals();
});
test('detail and edit loaders call only the owned read and catalogue; creation checks the evidence port', async () => {
  runtime.service.get = vi.fn(async () => sampleReview);
  runtime.service.options = vi.fn(async () => feedbackOptions);
  const props = { href: `/account/reviews/${reviewId}`, navigate: vi.fn() };
  const route = ReviewsRoute(props) as View;
  const child = route.props.children as View;
  let load!: (signal: AbortSignal) => Promise<unknown>;
  const detailLoads: Array<(signal: AbortSignal) => Promise<unknown>> = [];
  vi.mocked(useReviewRead).mockImplementation((fn) => {
    detailLoads.push(fn);
    return { loading: true, retry: vi.fn() };
  });
  const owned = driver(() => invoke(child));
  owned.render();
  expect(detailLoads).toHaveLength(2);
  await expect(detailLoads[0]!(new AbortController().signal)).resolves.toEqual(
    sampleReview,
  );
  expect(runtime.service.get).toHaveBeenCalledWith(
    reviewId,
    expect.any(AbortSignal),
  );
  expect(runtime.service.options).not.toHaveBeenCalled();
  await expect(detailLoads[1]!(new AbortController().signal)).resolves.toEqual(
    feedbackOptions,
  );
  expect(runtime.service.options).toHaveBeenCalledOnce();
  expect(runtime.service.get).toHaveBeenCalledOnce();
  expect(runtime.eligibility).not.toHaveBeenCalled();
  const editor = (
    ReviewsRoute({ ...props, href: `/trips/${eligibleBooking}/review` }) as View
  ).props.children as View;
  vi.mocked(useReviewRead).mockReturnValue({
    loading: false,
    value: { options: feedbackOptions, original: undefined },
    retry: vi.fn(),
  });
  const edit = driver(() => invoke(editor));
  const view = edit.render() as ReactNode;
  const ready = named(view, 'EditorReady');
  vi.mocked(useReviewRead).mockImplementation((fn) => {
    load = fn;
    return { loading: true, retry: vi.fn() };
  });
  const gate = driver(() => invoke(ready));
  gate.render();
  await expect(load(new AbortController().signal)).resolves.toBe('eligible');
  expect(runtime.eligibility).toHaveBeenCalledWith(
    eligibleBooking,
    expect.any(AbortSignal),
  );
  runtime.eligibility = vi.fn(async () => 'wrong' as 'eligible');
  gate.render();
  await expect(load(new AbortController().signal)).rejects.toMatchObject({
    kind: 'unavailable',
  });
});
