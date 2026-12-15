import { expect, test, vi } from 'vitest';
import { createFavouriteUpdates } from './favouriteUpdates';
import { requestFavourite } from './favouriteRequest';

const eventId = 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003';
const confirmation = {
  favoriteId: '0194e08c-8a21-7bd0-8c15-1e33cb4d0010',
  eventId,
  notificationStatus: 'REQUESTED',
  notifyAt: '2027-02-15T09:00:00+07:00',
};

function fixture() {
  const send = vi.fn<Parameters<typeof requestFavourite>[0]>();
  const updates = createFavouriteUpdates();
  const change = (save: boolean) =>
    updates.change(eventId, save, (signal) =>
      requestFavourite(send, eventId, save, signal),
    );
  return { send, change, state: () => updates.getSnapshot().get(eventId) };
}

test.each([true, false])(
  'retries an outage without claiming a membership change (save=%s)',
  async (save) => {
    const { send, change, state } = fixture();
    send
      .mockResolvedValueOnce(new Response(null, { status: 503 }))
      .mockResolvedValueOnce(
        save
          ? Response.json(confirmation)
          : new Response(null, { status: 204 }),
      );
    expect(await change(save)).toBe(false);
    expect(state()).toBe('failed');
    expect(await change(save)).toBe(true);
    expect(state()).toBe(save ? 'saved' : 'removed');
    expect(send).toHaveBeenCalledWith('/api/events/' + eventId + '/favorite', {
      method: save ? 'PUT' : 'DELETE',
      signal: expect.any(AbortSignal),
    });
  },
);

test.each([
  [401, 'signed-out'],
  [403, 'locked'],
  [404, 'missing'],
] as const)(
  'handles a %i without confirming a save',
  async (status, result) => {
    const { send, change, state } = fixture();
    send.mockResolvedValueOnce(new Response(null, { status }));
    expect(await change(true)).toBe(false);
    expect(state()).toBe(result);
  },
);

test.each([
  { ...confirmation, eventId: confirmation.favoriteId },
  { ...confirmation, notifyAt: 'not a date' },
  { ...confirmation, notificationStatus: 'UNKNOWN' },
  { ...confirmation, favoriteId: '' },
  null,
])('ignores invalid or mismatched save evidence %j', async (result) => {
  const { send, change, state } = fixture();
  send.mockResolvedValueOnce(Response.json(result));
  expect(await change(true)).toBe(false);
  expect(state()).toBe('failed');
});

test('accepts a canonical confirmation for a mixed-case event UUID', async () => {
  const send = vi.fn().mockResolvedValue(Response.json(confirmation));
  await expect(
    requestFavourite(
      send,
      eventId.toUpperCase(),
      true,
      new AbortController().signal,
    ),
  ).resolves.toBeUndefined();
});

test('rejects a malformed event id before making a request', async () => {
  const send = vi.fn();
  expect(
    await requestFavourite(send, '', true, new AbortController().signal),
  ).toBe('missing');
  expect(send).not.toHaveBeenCalled();
});
