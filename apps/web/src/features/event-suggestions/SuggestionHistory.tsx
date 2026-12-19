import { useEffect, useRef, useState } from 'react';
import type { ComponentProps } from 'react';
import {
  EventSuggestionInbox,
  type InboxNotification,
} from './EventSuggestionInbox';

// A signed-in transport owns the cursor. A notification, reconnect or
// favourite change invalidates the snapshot rather than appending an SSE hint.
export type SuggestionSource = {
  load: (signal: AbortSignal) => Promise<readonly InboxNotification[]>;
  subscribe: (invalidate: () => void) => () => void;
};

type HistoryState =
  | { status: 'loading' }
  | { status: 'failed' }
  | { status: 'ready'; items: readonly InboxNotification[] };

export function SuggestionHistory({
  source,
  onSearch,
}: {
  source: SuggestionSource;
  onSearch: ComponentProps<typeof EventSuggestionInbox>['onSearch'];
}) {
  const [history, setHistory] = useState<HistoryState>({ status: 'loading' });
  const region = useRef<HTMLDivElement>(null);
  const [attempt, retry] = useState(0);
  useEffect(() => {
    let disposed = false;
    let request: AbortController | undefined;
    async function refresh() {
      if (disposed) return;
      request?.abort();
      const controller = new AbortController();
      request = controller;
      setHistory({ status: 'loading' });
      try {
        const items = await source.load(controller.signal);
        if (!controller.signal.aborted) setHistory({ status: 'ready', items });
      } catch {
        if (!controller.signal.aborted) setHistory({ status: 'failed' });
      }
    }
    const unsubscribe = source.subscribe(() => {
      void refresh();
    });
    void refresh();
    return () => {
      disposed = true;
      request?.abort();
      unsubscribe();
    };
  }, [source, attempt]);
  return (
    <div
      ref={region}
      tabIndex={-1}
      aria-label="Suggestion history"
      role="region"
    >
      {history.status === 'loading' ? (
        <p role="status">Checking event suggestions…</p>
      ) : history.status === 'failed' ? (
        <div>
          <p role="alert">Could not refresh event suggestions.</p>
          <button
            className="rs-button"
            type="button"
            onClick={() => {
              region.current?.focus();
              retry((n) => n + 1);
            }}
          >
            Try again
          </button>
        </div>
      ) : (
        <EventSuggestionInbox
          notifications={history.items}
          onSearch={onSearch}
        />
      )}
    </div>
  );
}
