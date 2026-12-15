import { expect, test, vi } from 'vitest';
import { createFavouriteUpdates } from './favouriteUpdates';

function deferredWrite() {
  let resolve!: () => void;
  const promise = new Promise<void>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

test('only blocks a duplicate write for the same event, even in the same city', async () => {
  const updates = createFavouriteUpdates();
  const changed = vi.fn();
  const unsubscribe = updates.subscribe(changed);
  const first = deferredWrite();
  const save = updates.change('festival', true, () => first.promise);
  const duplicate = vi.fn();
  expect(await updates.change('festival', true, duplicate)).toBe(false);
  expect(duplicate).not.toHaveBeenCalled();
  expect(await updates.change('market', false, async () => {})).toBe(true);
  expect(updates.getSnapshot().get('festival')).toBe('pending');
  expect(updates.getSnapshot().get('market')).toBe('removed');
  unsubscribe();
  first.resolve();
  expect(await save).toBe(true);
  expect(updates.getSnapshot().get('festival')).toBe('saved');
  expect(changed).toHaveBeenCalledTimes(3);
});

test('a different spelling of the same UUID cannot bypass a pending save', async () => {
  const updates = createFavouriteUpdates();
  const id = 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003';
  const first = deferredWrite();
  const save = updates.change(id.toUpperCase(), true, () => first.promise);
  const remove = vi.fn();
  expect(await updates.change(id, false, remove)).toBe(false);
  expect(remove).not.toHaveBeenCalled();
  expect(updates.getSnapshot().get(id)).toBe('pending');
  first.resolve();
  expect(await save).toBe(true);
  expect(await updates.change(id, false, remove)).toBe(true);
  expect(updates.getSnapshot().size).toBe(1);
  expect(updates.getSnapshot().get(id)).toBe('removed');
});

test('a failed save is retryable without changing another event', async () => {
  const updates = createFavouriteUpdates();
  expect(
    await updates.change('a', true, async () => {
      throw new Error('Offline');
    }),
  ).toBe(false);
  expect(updates.getSnapshot().get('a')).toBe('failed');
  expect(await updates.change('a', true, async () => {})).toBe(true);
  expect(updates.getSnapshot().get('a')).toBe('saved');
});

test('late responses after eligibility changes cannot overwrite the new request', async () => {
  const updates = createFavouriteUpdates();
  const previous = deferredWrite();
  const send = vi.fn((_signal: AbortSignal) => previous.promise);
  const stale = updates.change('festival', true, send);
  updates.reset();
  expect(send.mock.calls[0]?.[0].aborted).toBe(true);
  expect(updates.getSnapshot().size).toBe(0);
  const next = deferredWrite();
  const removal = updates.change('festival', false, () => next.promise);
  previous.resolve();
  expect(await stale).toBe(false);
  expect(updates.getSnapshot().get('festival')).toBe('pending');
  next.resolve();
  expect(await removal).toBe(true);
  expect(updates.getSnapshot().get('festival')).toBe('removed');
});
