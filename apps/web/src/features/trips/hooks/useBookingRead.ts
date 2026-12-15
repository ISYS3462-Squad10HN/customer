import { useEffect, useState } from 'react';
import type { Booking } from '../model/booking.types';
import type { BookingService } from '../services/bookingService';
import { errorKind } from './useTrips';

type Loader<T> = (signal: AbortSignal) => Promise<T>;
type Request<T> = {
  load: Loader<T> | undefined;
  scope: unknown;
  attempt: number;
};
type Result<T> = {
  request: Request<T>;
  value?: T;
  error?: ReturnType<typeof errorKind>;
};

function firstRead<T>(load: Loader<T> | undefined, scope: unknown): Request<T> {
  return { load, scope, attempt: 0 };
}

function useRead<T>(load: Loader<T> | undefined, scope: unknown = load) {
  const [stored, setRequest] = useState<Request<T>>(firstRead(load, scope));
  const [result, setResult] = useState<Result<T> | null>(null);
  // A new source must not resurrect a result from an earlier visit to that source.
  const request =
    stored.load === load && stored.scope === scope
      ? stored
      : firstRead(load, scope);
  if (request !== stored) setRequest(request);

  useEffect(() => {
    const loader = request.load;
    if (!loader) return;
    const controller = new AbortController();
    void (async () => {
      try {
        const value = await loader(controller.signal);
        if (!controller.signal.aborted) setResult({ request, value });
      } catch (error) {
        if (!controller.signal.aborted)
          setResult({ request, error: errorKind(error) });
      }
    })();
    return () => controller.abort();
  }, [request]);
  const current = result?.request === request ? result : null;
  return {
    value: current?.value,
    error: current?.error,
    loading: Boolean(load) && current === null,
    retry: () =>
      setRequest((old) =>
        old === request ? { ...old, attempt: old.attempt + 1 } : old,
      ),
  };
}

export function useBookingRead(
  load: (signal: AbortSignal) => Promise<Booking>,
) {
  return useRead(load);
}

export function useRecentOrders(service: BookingService) {
  return useRead(service.recent, service);
}
