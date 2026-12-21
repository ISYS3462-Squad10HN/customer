import { test, expect, vi } from 'vitest';
import { authenticatedApi, requestApi } from '../../shared/http';
import { listEvents, loadEvent, writeEvent } from './eventApi';
import { requestFavourite } from './favouriteRequest';
import { openSandbox } from '../premium/HostedMembership';
const id = 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003';
const draft = {
  name: 'Festival',
  city: 'Seoul',
  country: 'KR',
  cityCode: 'KR-SEL',
  timeZone: 'Asia/Seoul',
  description: 'Spring',
  startDate: '2027-01-10',
  endDate: '2027-01-10',
};
const event = { ...draft, eventId: id };
const entry = { ...event, isLocked: false, isFavorite: true };
const signal = new AbortController().signal;
const store = {
  getAccessToken: () => 'synthetic',
  getSessionKey: () => 'first',
};
test.each(['POST', 'PUT', 'PATCH', 'DELETE'] as const)(
  'FE-S03: never replay a refused %s after session expiry',
  async (method) => {
    const send = vi
      .fn<typeof fetch>()
      .mockResolvedValue(new Response(null, { status: 401 }));
    const refresh = vi.fn(async () => 'refreshed' as const);
    const request = authenticatedApi(store, send, 10000, refresh);
    const path =
      method === 'POST'
        ? '/api/memberships/premium/checkout'
        : '/api/events/' + id;
    expect((await request(path, { method, signal })).status).toBe(401);
    expect(send).toHaveBeenCalledTimes(1);
    expect(refresh).not.toHaveBeenCalled();
  },
);
test('FE-S03: one authenticated transport preserves verbs and patch type and never sends customer identity in a favourite', async () => {
  const send = vi
    .fn<typeof fetch>()
    .mockResolvedValueOnce(Response.json(event, { status: 201 }))
    .mockResolvedValueOnce(Response.json(event))
    .mockResolvedValueOnce(Response.json(event))
    .mockResolvedValueOnce(
      Response.json({
        eventId: id,
        favoriteId: id,
        notificationStatus: 'REQUESTED',
        notifyAt: null,
      }),
    )
    .mockResolvedValueOnce(new Response(null, { status: 204 }))
    .mockResolvedValueOnce(new Response(null, { status: 204 }));
  const api = authenticatedApi(store, send);
  await writeEvent(api, signal, undefined, draft);
  await loadEvent(api, id, signal);
  await writeEvent(api, signal, event, { ...draft, name: 'Winter' });
  await requestFavourite(api, id, true, signal);
  await requestFavourite(api, id, false, signal);
  await writeEvent(api, signal, event);
  expect(send.mock.calls.map(([, init]) => init?.method ?? 'GET')).toEqual([
    'POST',
    'GET',
    'PATCH',
    'PUT',
    'DELETE',
    'DELETE',
  ]);
  const patch = send.mock.calls[2]?.[1];
  expect(new Headers(patch?.headers).get('Content-Type')).toBe(
    'application/merge-patch+json',
  );
  expect(patch?.body).toBe('{"name":"Winter"}');
  expect(send.mock.calls[3]?.[0]).toBe('/api/events/' + id + '/favorite');
  expect(send.mock.calls[3]?.[1]?.body).toBeUndefined();
  for (const [, init] of send.mock.calls)
    expect(new Headers(init?.headers).get('Authorization')).toBe(
      'Bearer synthetic',
    );
});
test('FE-S03: a public GET omits authorization and a pending signed-in GET cannot outlive its account', async () => {
  const send = vi.fn<typeof fetch>().mockResolvedValue(Response.json({}));
  await requestApi('/api/providers/search', { signal }, send);
  expect(send.mock.calls[0]?.[1]?.headers).toBeUndefined();
  let key = 'a';
  const api = authenticatedApi({ ...store, getSessionKey: () => key }, send);
  const read = api('/api/events', { signal });
  key = 'b';
  await expect(read).rejects.toMatchObject({ name: 'AbortError' });
  await expect(api('/api/../private', { signal })).rejects.toThrow(TypeError);
  await expect(
    api('/api/events', { signal: AbortSignal.abort() }),
  ).rejects.toMatchObject({ name: 'AbortError' });
  expect(send).toHaveBeenCalledTimes(2);
});
test('CP-EVENT-S01: redact even an unexpectedly full result and reject malformed dates or another event', async () => {
  const request = vi
    .fn()
    .mockResolvedValueOnce(Response.json({ items: [entry], nextCursor: null }))
    .mockResolvedValueOnce(Response.json({ ...event, endDate: '2027-02-30' }))
    .mockResolvedValueOnce(
      Response.json({ ...event, eventId: id.replace('d2', 'e2') }),
    );
  expect(await listEvents(request, signal, false)).toEqual([
    { eventId: id, isLocked: true },
  ]);
  await expect(loadEvent(request, id, signal)).rejects.toMatchObject({
    status: 502,
  });
  await expect(loadEvent(request, id, signal)).rejects.toMatchObject({
    status: 502,
  });
  await expect(loadEvent(request, 'not-an-id', signal)).rejects.toMatchObject({
    status: 404,
  });
});
test('CP-EVENT-M01: follow opaque cursors and reject repeated pages and locked favourites', async () => {
  const page = () => Response.json({ items: [entry], nextCursor: 'x &y' });
  const send = vi
    .fn()
    .mockResolvedValueOnce(page())
    .mockResolvedValueOnce(Response.json({ items: [entry], nextCursor: null }))
    .mockResolvedValueOnce(page())
    .mockResolvedValueOnce(page())
    .mockResolvedValueOnce(
      Response.json({
        items: [{ eventId: id, isLocked: true }],
        nextCursor: null,
      }),
    );
  expect(await listEvents(send, signal, true, true)).toEqual([entry]);
  expect(send.mock.calls[1]?.[0]).toBe('/api/events/favorites?cursor=x+%26y');
  await expect(listEvents(send, signal, true, true)).rejects.toMatchObject({
    status: 502,
  });
  await expect(listEvents(send, signal, true, true)).rejects.toMatchObject({
    status: 403,
  });
});
test('CP-SUB-S01: keep one payment key through uncertainty and only open the configured hosted origin', async () => {
  const open = vi.fn(),
    origin = 'https://checkout.example.invalid';
  const session = {
    paymentId: id,
    amountUsd: 100,
    status: 'REQUIRES_ACTION',
    checkoutUrl: origin + '/sandbox',
  };
  const send = vi
    .fn()
    .mockResolvedValueOnce(new Response(null, { status: 503 }))
    .mockResolvedValueOnce(
      Response.json(
        { ...session, checkoutUrl: origin + '.invalid/' },
        { status: 201 },
      ),
    )
    .mockResolvedValueOnce(Response.json(session, { status: 201 }));
  for (let i = 0; i < 2; i++)
    expect(await openSandbox(send, id, origin, signal, open)).toBe(
      'unavailable',
    );
  expect(open).not.toHaveBeenCalled();
  expect(await openSandbox(send, id, origin, signal, open)).toBe('pending');
  expect(open).toHaveBeenCalledWith(session.checkoutUrl);
  for (const [path, options] of send.mock.calls) {
    expect(path).toBe('/api/memberships/premium/checkout');
    expect(options.headers['Idempotency-Key']).toBe(id);
    expect(options.body).toBe('{"returnPath":"/account/premium"}');
  }
});
test.each([undefined, 'CARD_EXPIRED'])(
  'Premium legacy decline with optional reason %s',
  async (reason) => {
    const send = vi
      .fn()
      .mockResolvedValue(
        Response.json(
          { code: 'PAYMENT_FAILED', declineCode: 'expired_card', reason },
          { status: 402 },
        ),
      );
    expect(
      await openSandbox(
        send,
        id,
        'https://checkout.example.invalid',
        signal,
        vi.fn(),
      ),
    ).toBe('expired-card');
  },
);
