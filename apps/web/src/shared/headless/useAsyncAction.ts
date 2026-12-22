import { useCallback, useLayoutEffect, useRef, useState } from 'react';

// A synchronous lock handles two activations before React has rendered the busy state.
export function useAsyncAction() {
  const active = useRef<AbortController | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  useLayoutEffect(
    () => () => {
      active.current?.abort();
      active.current = null;
    },
    [],
  );
  const run = useCallback(
    async (action: (signal: AbortSignal) => Promise<void>) => {
      if (active.current) return;
      const request = new AbortController();
      active.current = request;
      setBusy(true);
      setError(undefined);
      try {
        await action(request.signal);
      } catch (cause) {
        if (!request.signal.aborted)
          setError(
            cause instanceof Error ? cause.message : 'Please try again.',
          );
      } finally {
        if (active.current === request) {
          active.current = null;
          setBusy(false);
        }
      }
    },
    [],
  );
  return { busy, error, run };
}
