import type { ApiRequest } from '../../shared/http';
import { ApiFailure, readPages } from '../../shared/pages';
import type { InboxNotification } from './EventSuggestionInbox';
import type { SuggestionSource } from './SuggestionHistory';

const uuid = /^[a-f\d]{8}-(?:[a-f\d]{4}-){3}[a-f\d]{12}$/i;
function decode(value: unknown): InboxNotification {
  const item = value as InboxNotification & {
    title: string;
    createdAt: string;
  };
  if (
    !item ||
    typeof item.notificationId !== 'string' ||
    !uuid.test(item.notificationId) ||
    typeof item.title !== 'string' ||
    typeof item.createdAt !== 'string' ||
    !Number.isFinite(Date.parse(item.createdAt)) ||
    ![
      'EVENT_ROOMS_SUGGESTED',
      'BOOKING_CONFIRMED',
      'BOOKING_CANCELLED',
      'REFUND_COMPLETED',
      'MEMBERSHIP_EXPIRED',
    ].includes(item.type) ||
    typeof item.read !== 'boolean'
  )
    throw new ApiFailure(502);
  if (item.type !== 'EVENT_ROOMS_SUGGESTED') return item;
  const event = item.event;
  if (
    event != null &&
    (typeof event !== 'object' ||
      Array.isArray(event) ||
      [
        event.name,
        event.city,
        event.country,
        event.cityCode,
        event.startDate,
      ].some((field) => field !== undefined && typeof field !== 'string'))
  )
    throw new ApiFailure(502);
  const providers = item.topProviders;
  if (
    providers !== undefined &&
    (!Array.isArray(providers) ||
      providers.length > 2 ||
      providers.some(
        (p) =>
          !p ||
          typeof p.providerId !== 'string' ||
          !uuid.test(p.providerId) ||
          typeof p.name !== 'string' ||
          typeof p.accommodationProviderName !== 'string' ||
          !['HOTEL', 'RESORT', 'MOTEL_HOSTEL', 'HOMESTAY'].includes(p.type) ||
          !Number.isFinite(p.pricePerNight) ||
          p.pricePerNight < 0 ||
          !Number.isSafeInteger(Math.round(p.pricePerNight * 100)) ||
          Math.round(p.pricePerNight * 100) / 100 !== p.pricePerNight ||
          (p.logoUrl != null && typeof p.logoUrl !== 'string') ||
          (p.overallRating !== null &&
            (!Number.isFinite(p.overallRating) ||
              p.overallRating < 1 ||
              p.overallRating > 5)),
      ))
  )
    throw new ApiFailure(502);
  return item;
}

// A stream frame is a hint, never evidence that a customer still owns a favourite.
export function createInboxSource(request: ApiRequest): SuggestionSource {
  return {
    async load(signal) {
      const rows: InboxNotification[] = [];
      for await (const page of readPages(
        request,
        '/api/notifications',
        signal,
        decode,
      ))
        rows.push(...page);
      return rows;
    },
    subscribe(invalidate) {
      const controller = new AbortController();
      const { signal } = controller;
      let last = '';
      let delay = 1000;
      let timer: number | undefined;
      let reconnect = false;
      async function listen() {
        if (signal.aborted) return;
        try {
          const response = await request('/api/notifications/stream', {
            signal,
            headers: {
              Accept: 'text/event-stream',
              ...(last ? { 'Last-Event-ID': last } : {}),
            },
          });
          if (signal.aborted) return;
          if (response.status === 401 || response.status === 403) {
            invalidate();
            return;
          }
          if (last && (response.status === 409 || response.status === 410)) {
            last = '';
            invalidate();
          }
          if (
            response.status !== 200 ||
            !response.body ||
            response.headers.get('content-type')?.split(';')[0]?.trim() !==
              'text/event-stream'
          )
            throw new Error('Stream unavailable');
          if (reconnect) invalidate();
          const reader = response.body
            .pipeThrough(new TextDecoderStream())
            .getReader();
          let buffer = '';
          let keepalives = 0;
          try {
            while (!signal.aborted) {
              const chunk = await reader.read();
              if (chunk.done || signal.aborted) break;
              buffer += chunk.value;
              if (buffer.length > 262144)
                throw new Error('Stream frame too large');
              const frames = buffer.split(/\r?\n\r?\n/);
              buffer = frames.pop() ?? '';
              for (const frame of frames) {
                // The server sends one immediately, then every 15s until normal rotation.
                // A connection that drops after the first heartbeat still needs backoff.
                if (frame.trim() === ':keepalive' && ++keepalives === 2)
                  delay = 1000;
                // Close the gap between the first list read and stream registration.
                if (!reconnect && frame.trim() === ':ready') invalidate();
                if (!/^data:/m.test(frame)) continue;
                const id = /^id: *([a-f0-9-]+)\r?$/im.exec(frame)?.[1];
                if (id && uuid.test(id)) {
                  if (last === id) continue;
                  last = id;
                }
                delay = 1000;
                invalidate();
              }
            }
          } finally {
            await reader.cancel();
          }
        } catch {
          // A disconnect never creates a notification or triggers a payment action.
        }
        if (!signal.aborted) {
          reconnect = true;
          timer = window.setTimeout(() => void listen(), delay);
          delay = Math.min(delay * 2, 30000);
        }
      }
      void listen();
      return () => {
        controller.abort();
        window.clearTimeout(timer);
      };
    },
  };
}
