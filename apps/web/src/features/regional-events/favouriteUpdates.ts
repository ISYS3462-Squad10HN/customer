import { eventKey, type FavouriteRefusal } from './favouriteRequest';

export type FavouriteWrite =
  'idle' | 'pending' | 'saved' | 'removed' | 'failed' | FavouriteRefusal;

// One instance per signed-in session. Different events can update independently.
export function createFavouriteUpdates() {
  const pending = new Map<string, AbortController>();
  const listeners = new Set<() => void>();
  let writes: ReadonlyMap<string, FavouriteWrite> = new Map();

  function publish(next: ReadonlyMap<string, FavouriteWrite>) {
    writes = next;
    for (const listener of listeners) listener();
  }

  return {
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getSnapshot: () => writes,
    reset() {
      for (const controller of pending.values()) controller.abort();
      pending.clear();
      publish(new Map());
    },
    async change(
      eventId: string,
      save: boolean,
      send: (signal: AbortSignal) => Promise<void | FavouriteRefusal>,
    ) {
      const key = eventKey(eventId);
      if (pending.has(key)) return false;
      const controller = new AbortController();
      pending.set(key, controller);
      publish(new Map(writes).set(key, 'pending'));
      let result: FavouriteWrite = save ? 'saved' : 'removed';
      try {
        const refusal = await send(controller.signal);
        if (refusal) result = refusal;
      } catch {
        result = 'failed';
      }
      // A transport can still settle after sign-out or lost eligibility.
      if (controller.signal.aborted) return false;
      pending.delete(key);
      publish(new Map(writes).set(key, result));
      return result === 'saved' || result === 'removed';
    },
  };
}
