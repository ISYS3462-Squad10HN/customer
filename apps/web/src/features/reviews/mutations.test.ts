import { expect, test, vi } from 'vitest';
import { ReviewMutations } from './runtime';
import { ReviewFailure } from './service';

test.each(['review', 'booking'])(
  'serializes %s writes across UUID case variants and retains uncertainty',
  async (scope) => {
    const gate = new ReviewMutations();
    const id = 'e345d98b-b0ed-4a8f-bec0-2ac6e27d0004';
    let reject!: (error: ReviewFailure) => void;
    const first = gate.run(
      `${scope}:${id.toUpperCase()}`,
      () =>
        new Promise<void>((_resolve, fail) => {
          reject = fail;
        }),
    );
    const duplicate = vi.fn(async () => undefined);
    expect(gate.state(`${scope}:${id}`)).toBe('pending');
    await expect(gate.run(`${scope}:${id}`, duplicate)).rejects.toMatchObject({
      kind: 'conflict',
    });
    reject(new ReviewFailure('uncertain'));
    await expect(first).rejects.toMatchObject({ kind: 'uncertain' });
    expect(gate.state(`${scope}:${id}`)).toBe('uncertain');
    await expect(gate.run(`${scope}:${id}`, duplicate)).rejects.toMatchObject({
      kind: 'uncertain',
    });
    expect(duplicate).not.toHaveBeenCalled();
  },
);

test('serializes duplicate saves and edit/archive for one review without blocking unrelated reviews', async () => {
  const gate = new ReviewMutations();
  const changed = vi.fn();
  const unsubscribe = gate.subscribe(changed);
  let finish!: (n: number) => void;
  const first = gate.run(
    'review:a',
    () =>
      new Promise<number>((resolve) => {
        finish = resolve;
      }),
  );
  expect(gate.state('review:a')).toBe('pending');
  await expect(gate.run('review:a', async () => 2)).rejects.toMatchObject({
    kind: 'conflict',
  });
  await expect(gate.run('review:b', async () => 3)).resolves.toBe(3);
  finish(1);
  await expect(first).resolves.toBe(1);
  expect(gate.state('review:a')).toBeUndefined();
  expect(gate.snapshot()).toBe(4);
  expect(changed).toHaveBeenCalledTimes(4);
  unsubscribe();
  await gate.run('review:a', async () => 4);
  expect(changed).toHaveBeenCalledTimes(4);
});
test('ambiguous failures remain blocked across page changes and have no automatic retry', async () => {
  const gate = new ReviewMutations();
  const write = vi.fn(async () => {
    throw new ReviewFailure('uncertain');
  });
  await expect(gate.run('booking:a', write)).rejects.toMatchObject({
    kind: 'uncertain',
  });
  await expect(gate.run('booking:a', write)).rejects.toMatchObject({
    kind: 'uncertain',
  });
  expect(write).toHaveBeenCalledOnce();
  expect(gate.state('booking:a')).toBe('uncertain');
});
test.each([
  'validation',
  'too-large',
  'unsupported-encoding',
  'unavailable',
  'not-found',
  'conflict',
  'unauthorized',
] as const)(
  'allows an explicit subsequent attempt after a definitive %s refusal',
  async (kind) => {
    const gate = new ReviewMutations();
    await expect(
      gate.run('a', async () => {
        throw new ReviewFailure(kind);
      }),
    ).rejects.toMatchObject({ kind });
    expect(gate.state('a')).toBeUndefined();
    await expect(gate.run('a', async () => 5)).resolves.toBe(5);
  },
);
test('unknown adapter failures are uncertain, not permission to resubmit', async () => {
  const gate = new ReviewMutations();
  await expect(
    gate.run('a', async () => {
      throw new Error('lost result');
    }),
  ).rejects.toMatchObject({ kind: 'uncertain' });
  expect(gate.state('a')).toBe('uncertain');
});
test('disposing a session aborts in-flight writes and discards a late success', async () => {
  const gate = new ReviewMutations();
  let finish!: (n: number) => void;
  let active!: AbortSignal;
  const write = gate.run('a', (signal) => {
    active = signal;
    return new Promise<number>((resolve) => {
      finish = resolve;
    });
  });
  gate.dispose();
  expect(active.aborted).toBe(true);
  await expect(gate.run('b', async () => 1)).rejects.toMatchObject({
    kind: 'unauthorized',
  });
  finish(2);
  await expect(write).rejects.toMatchObject({ kind: 'uncertain' });
  expect(gate.state('a')).toBe('uncertain');
  gate.activate();
  await expect(gate.run('b', async () => 3)).resolves.toBe(3);
});
