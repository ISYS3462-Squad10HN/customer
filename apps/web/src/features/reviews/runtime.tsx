import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from 'react';
import type { ReactNode } from 'react';
import { isId } from './model';
import type { Review } from './model';
import { ReviewChanges } from './reviewChanges';
import type { ReviewChange } from './reviewChanges';
export type { ReviewChange } from './reviewChanges';
import { failureKind, ReviewFailure } from './service';
import type { EligibilitySource, FailureKind, ReviewService } from './service';

function mutationTarget(key: string) {
  const colon = key.indexOf(':');
  const scope = key.slice(0, colon);
  const id = key.slice(colon + 1);
  return (scope === 'review' || scope === 'booking') && isId(id)
    ? `${scope}:${id.toLowerCase()}`
    : key;
}

// Per-login in-memory lock: no write is retried automatically, including after navigation.
export class ReviewMutations {
  private states = new Map<string, 'pending' | 'uncertain'>();
  private listeners = new Set<() => void>();
  private controllers = new Set<AbortController>();
  private revision = 0;
  private disposed = false;
  subscribe = (listener: () => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  snapshot = () => this.revision;
  state = (key: string) => this.states.get(mutationTarget(key));
  private changed() {
    this.revision++;
    this.listeners.forEach((listener) => listener());
  }
  activate() {
    this.disposed = false;
  }
  dispose() {
    this.disposed = true;
    this.controllers.forEach((controller) => controller.abort());
  }
  async run<T>(
    key: string,
    operation: (signal: AbortSignal) => Promise<T>,
  ): Promise<T> {
    const target = mutationTarget(key);
    if (this.disposed) throw new ReviewFailure('unauthorized');
    if (this.states.has(target))
      throw new ReviewFailure(
        this.states.get(target) === 'pending' ? 'conflict' : 'uncertain',
      );
    this.states.set(target, 'pending');
    this.changed();
    const controller = new AbortController();
    this.controllers.add(controller);
    try {
      const value = await operation(controller.signal);
      if (controller.signal.aborted || this.disposed)
        throw new ReviewFailure('uncertain');
      this.states.delete(target);
      this.changed();
      return value;
    } catch (error) {
      const kind =
        this.disposed ||
        controller.signal.aborted ||
        !(error instanceof ReviewFailure)
          ? 'uncertain'
          : error.kind;
      if (kind === 'uncertain') this.states.set(target, 'uncertain');
      else this.states.delete(target);
      this.changed();
      throw new ReviewFailure(
        kind,
        error instanceof ReviewFailure ? error.eligibleFrom : undefined,
      );
    } finally {
      this.controllers.delete(controller);
    }
  }
}

type Binding = {
  service: ReviewService;
  eligibility: EligibilitySource;
  sessionKey: string;
  onUnauthorized?: () => void;
  // App composition can discard related snapshots after an acknowledged write.
  onReviewChanged?: (change: ReviewChange) => void | Promise<void>;
};
type Runtime = Binding & {
  mutations: ReviewMutations;
  changes: ReviewChanges;
  publishChange: (
    change: ReviewChange,
    review?: Review,
  ) => void | Promise<void>;
  refused: boolean;
  refuse: () => void;
  notice: string;
  announce: (text: string) => void;
};
const context = createContext<Runtime | null>(null);
export function ReviewsProvider({
  children,
  ...binding
}: Binding & { children: ReactNode }) {
  const [previous, setPrevious] = useState({ ...binding, generation: 0 });
  const changed =
    previous.service !== binding.service ||
    previous.eligibility !== binding.eligibility ||
    previous.sessionKey !== binding.sessionKey;
  const scope = changed
    ? { ...binding, generation: previous.generation + 1 }
    : previous;
  if (changed) setPrevious(scope);
  return (
    <ReviewSession key={scope.generation} {...binding}>
      {children}
    </ReviewSession>
  );
}
function ReviewSession({
  children,
  ...binding
}: Binding & { children: ReactNode }) {
  const { onUnauthorized, onReviewChanged } = binding;
  const [refused, setRefused] = useState(false);
  const refusal = useRef(false);
  const [notice, announce] = useState('');
  const [mutations] = useState(() => new ReviewMutations());
  const [changes] = useState(() => new ReviewChanges());
  const publishChange = useCallback(
    (change: ReviewChange, review?: Review) => {
      const metadata = {
        action: change.action,
        bookingId: change.bookingId,
        reviewId: change.reviewId,
      };
      changes.publish({ ...metadata, review });
      return onReviewChanged?.(metadata);
    },
    [changes, onReviewChanged],
  );
  const refuse = useCallback(() => {
    if (refusal.current) return;
    refusal.current = true;
    mutations.dispose();
    setRefused(true);
    try {
      onUnauthorized?.();
    } catch {
      /* The local session is closed even when its owner callback fails. */
    }
  }, [mutations, onUnauthorized]);
  useEffect(() => {
    mutations.activate();
    return () => mutations.dispose();
  }, [mutations]);
  return (
    <context.Provider
      value={{
        ...binding,
        mutations,
        changes,
        publishChange,
        refused,
        refuse,
        notice,
        announce,
      }}
    >
      {children}
    </context.Provider>
  );
}
export function useReviews() {
  const runtime = useContext(context);
  if (!runtime)
    throw new Error(
      'ReviewsProvider must supply the authenticated review binding',
    );
  return runtime;
}
export function useMutationState(key: string) {
  const { mutations } = useReviews();
  useSyncExternalStore(
    mutations.subscribe,
    mutations.snapshot,
    mutations.snapshot,
  );
  return mutations.state(key);
}
export function useReviewRead<T>(load: (signal: AbortSignal) => Promise<T>) {
  const { refuse } = useReviews();
  const [attempt, setAttempt] = useState(0);
  const request = useMemo(() => ({ load, attempt }), [load, attempt]);
  const [result, setResult] = useState<{
    request: typeof request;
    value?: T;
    error?: FailureKind;
  } | null>(null);
  useEffect(() => {
    const controller = new AbortController();
    const timer = setTimeout(() => {
      if (!controller.signal.aborted) {
        controller.abort();
        setResult({ request, error: 'unavailable' });
      }
    }, 10000);
    void Promise.resolve()
      .then(() => {
        if (controller.signal.aborted) throw new ReviewFailure('unavailable');
        return load(controller.signal);
      })
      .then((value) => {
        if (!controller.signal.aborted) setResult({ request, value });
      })
      .catch((error) => {
        if (!controller.signal.aborted) {
          const kind = failureKind(error);
          if (kind === 'unauthorized') refuse();
          setResult({ request, error: kind });
        }
      })
      .finally(() => clearTimeout(timer));
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [request, load, refuse]);
  return {
    ...(result?.request === request ? result : {}),
    loading: result?.request !== request,
    retry: () => setAttempt((old) => old + 1),
  };
}
