import { useEffect, useState } from 'react';
import type {
  Booking,
  BookingGroup,
  BookingPage,
} from '../model/booking.types';
import type { BookingService } from '../services/bookingService';
import { BookingReadError } from '../services/bookingService';
import { mergeBookingPage } from './paging';
import type { TripsMemory } from '../model/tripsMemory';

type Request = {
  service: BookingService;
  group: BookingGroup;
  cursor: string | null;
  attempt: number;
  previous: Booking[];
  seen: string[];
  saved?: BookingPage;
};
type Result = {
  request: Request;
  page?: BookingPage;
  error?: ReturnType<typeof errorKind>;
};
export const errorKind = (error: unknown) =>
  error instanceof BookingReadError ? error.kind : 'unavailable';

function firstPage(service: BookingService, group: BookingGroup): Request {
  return { service, group, cursor: null, attempt: 0, previous: [], seen: [] };
}

/** SCAFFOLD [Khôi / khoile4058565] integrate shared usePagedResults (#116).
 * This feature-local coordinator uses the same group/cursor/signal loader boundary.
 * Mount once per authenticated session; never retain customer pages globally.
 */
export function useTrips(
  service: BookingService,
  group: BookingGroup,
  memory?: TripsMemory,
) {
  const [stored, setRequest] = useState<Request>(() => {
    const saved = memory?.read(group);
    return {
      ...firstPage(service, group),
      ...(saved ? { saved: saved.page, seen: saved.seen } : {}),
    };
  });
  const [result, setResult] = useState<Result | null>(null);
  // Reset before rendering when the source changes, even without a keyed remount.
  const request =
    stored.service === service && stored.group === group
      ? stored
      : firstPage(service, group);
  if (request !== stored) setRequest(request);

  useEffect(() => {
    if (request.saved) return;
    const controller = new AbortController();
    void (async () => {
      try {
        const page = await request.service.list({
          group: request.group,
          cursor: request.cursor,
          limit: 20,
          signal: controller.signal,
        });
        const items = mergeBookingPage(
          request.previous,
          page,
          request.cursor,
          request.seen,
        );
        if (!controller.signal.aborted) {
          memory?.write(
            group,
            { items, nextCursor: page.nextCursor },
            request.cursor === null
              ? request.seen
              : [...request.seen, request.cursor],
          );
          setResult({ request, page: { items, nextCursor: page.nextCursor } });
        }
      } catch (error) {
        if (!controller.signal.aborted)
          setResult({ request, error: errorKind(error) });
      }
    })();
    return () => controller.abort();
  }, [request, memory, group]);

  const current = request.saved
    ? { request, page: request.saved, error: undefined }
    : result?.request === request
      ? result
      : null;
  const error = current?.error;
  const denied = error === 'unauthorized' || error === 'not-found';
  const items = denied ? [] : (current?.page?.items ?? request.previous);
  const nextCursor = current?.page?.nextCursor ?? null;
  return {
    items,
    error,
    loading: current === null,
    hasMore: nextCursor !== null,
    loadingMore: current === null && request.cursor !== null,
    retry: () => {
      if (error && !denied)
        setRequest((old) =>
          old === request ? { ...old, attempt: old.attempt + 1 } : old,
        );
    },
    refresh: () => {
      memory?.forget(group);
      setRequest((old) => (old === request ? firstPage(service, group) : old));
    },
    loadMore: () => {
      if (nextCursor !== null && current?.page)
        setRequest((old) =>
          old === request
            ? {
                ...request,
                saved: undefined,
                cursor: nextCursor,
                attempt: old.attempt + 1,
                previous: items,
                seen:
                  request.cursor === null
                    ? request.seen
                    : [...request.seen, request.cursor],
              }
            : old,
        );
    },
  };
}
