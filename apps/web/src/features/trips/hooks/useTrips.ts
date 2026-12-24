import { usePagedResults } from '../../../shared/headless/usePagedResults';
import type { Booking, BookingGroup } from '../model/booking.types';
import type { BookingService } from '../services/bookingService';
import { BookingReadError } from '../services/bookingService';
import { mergeBookingPage } from './paging';
import type { TripsMemory } from '../model/tripsMemory';

export const errorKind = (error: unknown) =>
  error instanceof BookingReadError ? error.kind : 'unavailable';

export function useTrips(
  service: BookingService,
  group: BookingGroup,
  memory?: TripsMemory,
) {
  const page = usePagedResults<
    Booking,
    BookingGroup,
    ReturnType<typeof errorKind>
  >({
    source: service,
    query: group,
    memory: memory?.service === service ? memory : undefined,
    load: (cursor, signal) =>
      service.list({ group, cursor, limit: 20, signal }),
    merge: mergeBookingPage,
    failure: errorKind,
    hideOnError: (error) => error === 'unauthorized' || error === 'not-found',
    retainOnRefreshError: (error) =>
      error === 'invalid' || error === 'unavailable',
  });
  const {
    items,
    partial,
    error,
    loading,
    loadingMore,
    hasMore,
    loadMore,
    retry,
    refresh,
  } = page;
  return {
    items,
    partial,
    error,
    loading,
    loadingMore,
    hasMore,
    loadMore,
    retry,
    refresh,
  };
}
