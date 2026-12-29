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

test('CP-EVENT-M03: quiet stream rotations recover quickly but short failures back off', async () => {
  vi.useFakeTimers();
  const stream = (data: string) =>
    new Response(data, { headers: { 'Content-Type': 'text/event-stream' } });
  const send = vi
    .fn()
    .mockResolvedValueOnce(stream('id: ' + id + '\ndata: {}\n\n'))
    .mockResolvedValueOnce(stream(':keepalive\n\n'))
    .mockResolvedValueOnce(stream(':keepalive\n\n:keepalive\n\n'))
    .mockResolvedValueOnce(new Response(null, { status: 401 }));
  const refresh = vi.fn();
  const stop = createInboxSource(send).subscribe(refresh);
  try {
    await vi.advanceTimersByTimeAsync(2005);
    expect(send).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1000);
    expect(send).toHaveBeenCalledTimes(3);
    expect(refresh).toHaveBeenCalledTimes(3);
    await vi.advanceTimersByTimeAsync(1000);
    expect(send).toHaveBeenCalledTimes(4);
    expect(send.mock.calls[3]?.[1].headers['Last-Event-ID']).toBe(id);
  } finally {
    stop();
    vi.useRealTimers();
  }
});

test('CP-EVENT-M03: only keepalives on the same connection reset backoff', async () => {
  vi.useFakeTimers();
  const headers = { 'Content-Type': 'text/event-stream' };
  const heartbeat = ':keepalive\n\n';
  const send = vi
    .fn()
    .mockResolvedValueOnce(new Response(heartbeat, { headers }))
    .mockResolvedValueOnce(new Response(heartbeat, { headers }))
    .mockImplementationOnce(() => {
      const body = new ReadableStream({
        start(controller) {
          const bytes = new TextEncoder().encode(heartbeat);
          controller.enqueue(bytes);
          setTimeout(() => {
            controller.enqueue(bytes);
            controller.close();
          }, 15000);
        },
      });
      return new Response(body, { headers });
    })
    .mockResolvedValueOnce(new Response(null, { status: 401 }));
  const stop = createInboxSource(send).subscribe(vi.fn());
  try {
    await vi.advanceTimersByTimeAsync(2005);
    expect(send).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1000);
    expect(send).toHaveBeenCalledTimes(3);
    await vi.advanceTimersByTimeAsync(15000);
    expect(send).toHaveBeenCalledTimes(3);
    await vi.advanceTimersByTimeAsync(1000);
    expect(send).toHaveBeenCalledTimes(4);
  } finally {
    stop();
    vi.useRealTimers();
  }
});

test('CP-EVENT-M03: fragmented keepalives recover from capped retries without replacing the cursor', async () => {
  vi.useFakeTimers();
  const headers = { 'Content-Type': 'text/event-stream' };
  const send = vi
    .fn()
    .mockResolvedValueOnce(
      new Response('id: ' + id + '\ndata: {}\n\n', { headers }),
    );
  const delays = [1000, 2000, 4000, 8000, 16000, 30000, 30000];
  for (const _ of delays.slice(1))
    send.mockResolvedValueOnce(new Response(':keepalive\r\n\r\n', { headers }));
  const fragments = new ReadableStream({
    start(controller) {
      for (const part of [
        ':keep',
        'alive\r\n\r',
        '\n:keepali',
        've\r\n',
        '\r\n',
      ])
        controller.enqueue(new TextEncoder().encode(part));
      controller.close();
    },
  });
  send
    .mockResolvedValueOnce(new Response(fragments, { headers }))
    .mockResolvedValueOnce(new Response(null, { status: 403 }));
  const refresh = vi.fn();
  const stop = createInboxSource(send).subscribe(refresh);
  try {
    for (const [index, delay] of delays.entries()) {
      await vi.advanceTimersByTimeAsync(delay - 1);
      expect(send).toHaveBeenCalledTimes(index + 1);
      await vi.advanceTimersByTimeAsync(1);
      expect(send).toHaveBeenCalledTimes(index + 2);
    }
    expect(refresh).toHaveBeenCalledTimes(delays.length + 1);
    await vi.advanceTimersByTimeAsync(999);
    expect(send).toHaveBeenCalledTimes(delays.length + 1);
    await vi.advanceTimersByTimeAsync(1);
    expect(send).toHaveBeenCalledTimes(delays.length + 2);
    for (const [, options] of send.mock.calls.slice(1))
      expect(options.headers['Last-Event-ID']).toBe(id);
    await vi.advanceTimersByTimeAsync(30000);
    expect(send).toHaveBeenCalledTimes(delays.length + 2);
  } finally {
    stop();
    vi.useRealTimers();
  }
});

test.each([410, 503, 401, 403])(
  'CP-EVENT-M03: recover a resumed Inbox stream after HTTP %i',
  async (status) => {
    vi.useFakeTimers();
    const stream = (data: string) =>
      new Response(data, { headers: { 'Content-Type': 'text/event-stream' } });
    const send = vi
      .fn()
      .mockResolvedValueOnce(stream('id: ' + id + '\ndata: {}\n\n'))
      .mockResolvedValueOnce(new Response(null, { status }))
      .mockResolvedValueOnce(stream(':ready\n\n'));
    const refresh = vi.fn();
    const stop = createInboxSource(send).subscribe(refresh);
    try {
      await vi.advanceTimersByTimeAsync(5);
      expect(refresh).toHaveBeenCalledTimes(1);
      await vi.advanceTimersByTimeAsync(1000);
      expect(send.mock.calls[1]?.[1].headers['Last-Event-ID']).toBe(id);
      // Invalidate on a reset or an authentication or authorization failure, but keep the snapshot on 503.
      expect(refresh).toHaveBeenCalledTimes(status === 503 ? 1 : 2);
      await vi.advanceTimersByTimeAsync(2000);
      if (status === 401 || status === 403) {
        expect(send).toHaveBeenCalledTimes(2);
        return;
      }
      expect(send).toHaveBeenCalledTimes(3);
      const headers = send.mock.calls[2]?.[1].headers;
      if (status === 410) expect(headers).not.toHaveProperty('Last-Event-ID');
      else expect(headers['Last-Event-ID']).toBe(id);
      expect(refresh).toHaveBeenCalledTimes(status === 410 ? 3 : 2);
    } finally {
      stop();
      vi.useRealTimers();
    }
  },
);

test('CP-EVENT-M03: a late cursor reset cannot refresh a replacement session', async () => {
  vi.useFakeTimers();
  let finishReset!: (response: Response) => void;
  const pending = new Promise<Response>((resolve) => {
    finishReset = resolve;
  });
  const stream = (data: string) =>
    new Response(data, { headers: { 'Content-Type': 'text/event-stream' } });
  const send = vi
    .fn()
    .mockResolvedValueOnce(stream('id: ' + id + '\ndata: {}\n\n'))
    .mockReturnValueOnce(pending)
    .mockResolvedValueOnce(stream(':ready\n\n'));
  const source = createInboxSource(send);
  const first = vi.fn();
  const second = vi.fn();
  const stopFirst = source.subscribe(first);
  let stopSecond: (() => void) | undefined;
  try {
    await vi.advanceTimersByTimeAsync(1005);
    expect(send.mock.calls[1]?.[1].headers['Last-Event-ID']).toBe(id);
    stopFirst();
    stopSecond = source.subscribe(second);
    expect(send.mock.calls[2]?.[1].headers).not.toHaveProperty('Last-Event-ID');
    finishReset(new Response(null, { status: 410 }));
    await vi.advanceTimersByTimeAsync(5);
    expect(first).toHaveBeenCalledTimes(1);
    expect(second).toHaveBeenCalledTimes(1);
    stopSecond?.();
    await vi.advanceTimersByTimeAsync(30000);
    expect(send).toHaveBeenCalledTimes(3);
  } finally {
    stopFirst();
    stopSecond?.();
    vi.useRealTimers();
  }
});
