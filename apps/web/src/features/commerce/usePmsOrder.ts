import { useCallback, useEffect, useRef, useState } from 'react';
import { navigate } from '../../app/navigation';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { api } from './commerceService';
import {
  partnerLink,
  partnerPath,
  pollDelay,
  readOrder,
  type PmsOrder,
} from './pmsStay';
import { useOnline } from './session';

const RECHECK_MS = 10_000;

export type OrderAction = 'quote' | 'payment-return' | 'cancellation';

/** Reads one partner stay, keeps it current while its owner decides, and sends the customer's steps. */
export function usePmsOrder(id: string, hasReturned: boolean) {
  const online = useOnline();
  const { run: runAction, busy, error } = useAsyncAction();
  const [order, setOrder] = useState<PmsOrder>();
  const [isStale, setIsStale] = useState(false);
  // A lost reply may hide a change, so even a settled order is read again after one.
  const [failures, setFailures] = useState(0);
  // Whether a later check already showed what became of the failed action.
  const [hasRecovered, setHasRecovered] = useState(false);
  // The return from the payment page is reported until Commerce has recorded it.
  const mustReportReturn = useRef(hasReturned);
  const url = partnerPath + '/' + id;

  const run = useCallback(
    (action: Parameters<typeof runAction>[0]) => {
      setHasRecovered(false);
      return runAction(action);
    },
    [runAction],
  );
  const send = useCallback(
    (action?: OrderAction, body: unknown = {}) =>
      run(async (signal) => {
        try {
          const answer = action
            ? await api<PmsOrder>(url + '/' + action, signal, body)
            : await api<PmsOrder>(url, signal);
          setOrder(readOrder(answer, id));
        } catch (cause) {
          if (!signal.aborted) setFailures((count) => count + 1);
          throw cause;
        }
        setIsStale(false);
        setFailures(0);
        if (action !== 'payment-return') return;
        mustReportReturn.current = false;
        navigate(partnerLink(id), true);
      }),
    [run, url, id],
  );
  const load = useCallback(
    () => send(mustReportReturn.current ? 'payment-return' : undefined),
    [send],
  );
  useEffect(() => {
    if (online) void load();
  }, [online, load]);

  // Checks quietly, so an update never disables a button or interrupts a screen reader.
  useEffect(() => {
    if (!order || busy || !online) return;
    const request = new AbortController();
    const check = async () => {
      try {
        const latest = readOrder(await api<PmsOrder>(url, request.signal), id);
        setOrder(latest);
        setIsStale(false);
        if (failures > 0) setHasRecovered(true);
        setFailures(0);
      } catch {
        if (request.signal.aborted) return;
        setIsStale(true);
        setFailures((count) => count + 1);
      }
    };
    const checkWhenShown = () => {
      if (!document.hidden) void check();
    };
    const delay = pollDelay(order) ?? (failures > 0 ? RECHECK_MS : undefined);
    const timer = delay && setTimeout(() => void check(), delay);
    document.addEventListener('visibilitychange', checkWhenShown);
    // The Back button can restore this page from memory without loading it again.
    window.addEventListener('pageshow', checkWhenShown);
    return () => {
      clearTimeout(timer);
      request.abort();
      document.removeEventListener('visibilitychange', checkWhenShown);
      window.removeEventListener('pageshow', checkWhenShown);
    };
  }, [order, busy, online, failures, url, id]);

  return {
    order,
    busy,
    error: hasRecovered ? undefined : error,
    online,
    isStale,
    isReturning: mustReportReturn,
    run,
    send,
    load,
  };
}
