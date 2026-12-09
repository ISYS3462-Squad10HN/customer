import { useEffect, useState } from 'react';
import type { Booking } from '../model/booking.types';
import type { BookingService } from '../services/bookingService';
import { errorKind } from './useTrips';

type Loader<T> = (signal: AbortSignal) => Promise<T>;
type Result<T> = { attempt: number; load: Loader<T>; value?: T; error?: ReturnType<typeof errorKind> };
function useRead<T>(load: Loader<T> | undefined) {
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState<Result<T> | null>(null);
  useEffect(() => {
    if (!load) return;
    const controller = new AbortController();
    void (async () => {
      try {
        const value = await load(controller.signal);
        if (!controller.signal.aborted) setResult({ attempt, load, value });
      } catch (error) {
        if (!controller.signal.aborted) setResult({ attempt, load, error: errorKind(error) });
      }
    })();
    return () => controller.abort();
  }, [load, attempt]);
  const current = load && result?.load === load && result.attempt === attempt ? result : null;
  return { value: current?.value, error: current?.error, loading: Boolean(load) && current === null,
    retry: () => setAttempt(old => old + 1) };
}
export function useBookingRead(load: (signal: AbortSignal) => Promise<Booking>) { return useRead(load); }
export function useRecentOrders(service: BookingService) { return useRead(service.recent); }
