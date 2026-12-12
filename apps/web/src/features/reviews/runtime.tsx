import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  useSyncExternalStore,
} from 'react';
import type { ReactNode } from 'react';
import { failureKind, ReviewFailure } from './service';
import type { EligibilitySource, FailureKind, ReviewService } from './service';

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
  state = (key: string) => this.states.get(key);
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
    if (this.disposed) throw new ReviewFailure('unauthorized');
    if (this.states.has(key))
      throw new ReviewFailure(
        this.states.get(key) === 'pending' ? 'conflict' : 'uncertain',
      );
    this.states.set(key, 'pending');
    this.changed();
    const controller = new AbortController();
    this.controllers.add(controller);
    try {
      const value = await operation(controller.signal);
      if (controller.signal.aborted || this.disposed)
        throw new ReviewFailure('uncertain');
      this.states.delete(key);
      this.changed();
      return value;
    } catch (error) {
      const kind =
        this.disposed ||
        controller.signal.aborted ||
        !(error instanceof ReviewFailure)
          ? 'uncertain'
          : error.kind;
      if (kind === 'uncertain') this.states.set(key, 'uncertain');
      else this.states.delete(key);
      this.changed();
      throw new ReviewFailure(kind);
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
};
type Runtime = Binding & {
  mutations: ReviewMutations;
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
  const { onUnauthorized } = binding;
  const [refused, setRefused] = useState(false);
  const [notice, announce] = useState('');
  const [mutations] = useState(() => new ReviewMutations());
  const refuse = useCallback(() => {
    setRefused(true);
    onUnauthorized?.();
  }, [onUnauthorized]);
  useEffect(() => {
    mutations.activate();
    return () => mutations.dispose();
  }, [mutations]);
  return (
    <context.Provider
      value={{ ...binding, mutations, refused, refuse, notice, announce }}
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
