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
  ) {
    if (mutations.state(key)) return;
    setError(undefined);
    try {
      const value = await mutations.run(key, operation);
      announce(message);
      if (alive.current) success(value);
    } catch (failure) {
      if (alive.current) {
        const kind = failureKind(failure);
        if (kind === 'unauthorized') refuse();
        setError(kind);
      }
    }
  }
  return { state, error, run };
}
