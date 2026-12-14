import { useEffect, useRef, useState } from 'react';
import { failureKind } from './service';
import type { FailureKind } from './service';
import { useMutationState, useReviews } from './runtime';

export function useReviewAction(key: string) {
  const { mutations, refuse, announce } = useReviews();
  const state = useMutationState(key);
  const [error, setError] = useState<FailureKind | undefined>();
  const alive = useRef(false);
  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);
  async function run<T>(
    operation: (signal: AbortSignal) => Promise<T>,
    message: string,
    success: (value: T) => void,
    committed?: (value: T) => void | Promise<void>,
  ) {
    if (mutations.state(key)) return;
    setError(undefined);
    let value: T;
    try {
      value = await mutations.run(key, operation);
    } catch (failure) {
      const kind = failureKind(failure);
      // A same-login refusal invalidates every private review view, even after navigation.
      // Disposed login operations become uncertain in ReviewMutations, not unauthorized.
      if (kind === 'unauthorized') refuse();
      if (alive.current) setError(kind);
      return;
    }
    announce(message);
    const refreshFailed = () =>
      announce(message + ' Refresh related views to see the latest status.');
    try {
      void Promise.resolve(committed?.(value)).catch(refreshFailed);
    } catch {
      // A consumer refresh failure cannot undo an acknowledged write or permit a retry.
      refreshFailed();
    }
    if (alive.current) success(value);
  }
  return { state, error, run };
}
