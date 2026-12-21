// @vitest-environment jsdom
import { test, expect, vi } from 'vitest';
import { createInboxSource } from './inboxSource';
const id = '0194e08c-8a21-7bd0-8c15-1e33cb4d2001';
const item = {
  title: 'Seoul stays',
  createdAt: '2027-01-01T12:00:00Z',
  notificationId: id,
  type: 'EVENT_ROOMS_SUGGESTED',
  read: false,
  event: { name: 'Festival', city: 'Seoul', country: 'KR', cityCode: 'KR-SEL' },
  topProviders: [],
};
test('CP-EVENT-M03: load signed-in history, reject a malformed provider and a failed read', async () => {
  const send = vi
    .fn()
    .mockResolvedValueOnce(Response.json({ items: [item], nextCursor: null }))
    .mockResolvedValueOnce(
      Response.json({
        items: [{ ...item, topProviders: [{}] }],
        nextCursor: null,
      }),
    )
    .mockResolvedValueOnce(new Response(null, { status: 503 }));
  const source = createInboxSource(send);
  const signal = new AbortController().signal;
  expect(await source.load(signal)).toEqual([item]);
  expect(send).toHaveBeenCalledWith('/api/notifications', { signal });
  await expect(source.load(signal)).rejects.toMatchObject({ status: 502 });
  await expect(source.load(signal)).rejects.toMatchObject({ status: 503 });
});
test('CP-EVENT-M02: keep exact cents and reject fractional cents in provider suggestions', async () => {
  const provider = {
    providerId: id,
    accommodationProviderName: 'Seoul Stays',
    name: 'City Hotel',
    type: 'HOTEL',
    overallRating: 4.2,
  };
  for (const pricePerNight of [19.99, 0.29, 19.991]) {
    const notification = {
      ...item,
      topProviders: [{ ...provider, pricePerNight }],
    };
    const result = createInboxSource(async () =>
      Response.json({ items: [notification], nextCursor: null }),
    ).load(new AbortController().signal);
    if (pricePerNight === 19.991)
      await expect(result).rejects.toMatchObject({ status: 502 });
    else expect(await result).toEqual([notification]);
  }
});
test('CP-EVENT-U02: split frames, replay, Last-Event-ID, reconnect snapshot and cleanup', async () => {
  vi.useFakeTimers();
  try {
    const send = vi.fn().mockImplementation(async () => {
      const stream = new ReadableStream({
        start(controller) {
          for (const part of [
            ':ready\n\n: heartbeat\n\nid: ' + id + '\r\n',
            'event: notification\r\ndata: {}\r\n\r\n',
            'id: ' + id + '\ndata: {}\n\n',
          ])
            controller.enqueue(new TextEncoder().encode(part));
          controller.close();
        },
      });
      return new Response(stream, {
        headers: { 'Content-Type': 'text/event-stream; charset=utf-8' },
      });
    });
    const invalidate = vi.fn();
    const stop = createInboxSource(send).subscribe(invalidate);
    await vi.advanceTimersByTimeAsync(5);
    expect(invalidate).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1000);
    expect(send.mock.calls[1]?.[1].headers['Last-Event-ID']).toBe(id);
    expect(invalidate).toHaveBeenCalledTimes(3);
    stop();
    expect(send.mock.calls[1]?.[1].signal.aborted).toBe(true);
    await vi.advanceTimersByTimeAsync(10000);
    expect(send).toHaveBeenCalledTimes(2);
  } finally {
    vi.useRealTimers();
  }
});
