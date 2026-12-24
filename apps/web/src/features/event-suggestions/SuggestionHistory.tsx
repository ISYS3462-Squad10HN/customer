import { useEffect, useRef, useState } from 'react';
import type { ComponentProps } from 'react';
import {
  EventSuggestionInbox,
  type InboxNotification,
} from './EventSuggestionInbox';
import {
  EmptyState,
  ErrorState,
  LoadingState,
  OfflineState,
} from '../../shared/ui/StateView';
import { useOnline } from '../../shared/headless/useOnline';
import { setBadge } from '../../shared/headless/navBadges';

// A signed-in transport owns the cursor. A notification, reconnect or
// favourite change invalidates the snapshot rather than appending an SSE hint.
export type SuggestionSource = {
  load: (signal: AbortSignal) => Promise<readonly InboxNotification[]>;
  subscribe: (invalidate: () => void) => () => void;
};

type HistoryState =
  | { status: 'loading' }
  | {
      status: 'ready' | 'refreshing' | 'failed';
      items: readonly InboxNotification[];
    };

const titles = new Map([
  ['BOOKING_CONFIRMED', 'Booking confirmed'],
  ['BOOKING_CANCELLED', 'Booking cancelled'],
  ['REFUND_COMPLETED', 'Refund completed'],
  ['MEMBERSHIP_EXPIRED', 'Premium membership expired'],
]);

export function SuggestionHistory({
  premium = true,
  source,
  onSearch,
}: {
  premium?: boolean;
  source: SuggestionSource;
  onSearch: ComponentProps<typeof EventSuggestionInbox>['onSearch'];
}) {
  const [history, setHistory] = useState<HistoryState>({ status: 'loading' });
  const region = useRef<HTMLDivElement>(null);
  const online = useOnline();
  const [attempt, retry] = useState(0);
  const previousSource = useRef<SuggestionSource | null>(null);
  useEffect(() => {
    let disposed = false;
    let request: AbortController | undefined;
    async function refresh(background = false) {
      if (disposed) return;
      request?.abort();
      const controller = new AbortController();
      request = controller;
      // Keep ordinary links mounted, but recheck eligibility before showing suggestions.
      setHistory((previous) =>
        background && 'items' in previous
          ? {
              status: 'refreshing',
              items: previous.items.filter((item) => titles.has(item.type)),
            }
          : { status: 'loading' },
      );
      try {
        const items = await source.load(controller.signal);
        if (!controller.signal.aborted) setHistory({ status: 'ready', items });
      } catch {
        if (!controller.signal.aborted) {
          setHistory((previous) => ({
            status: 'failed',
            items: previous.status === 'refreshing' ? previous.items : [],
          }));
        }
      }
    }
    const unsubscribe = source.subscribe(() => {
      void refresh(true);
    });
    void refresh(previousSource.current === source);
    previousSource.current = source;
    return () => {
      disposed = true;
      request?.abort();
      unsubscribe();
    };
  }, [source, attempt]);
  useEffect(() => {
    if (history.status !== 'ready') return;
    const unread = history.items.filter(
      (item) =>
        item.read === false &&
        (titles.has(item.type) ||
          (premium && item.type === 'EVENT_ROOMS_SUGGESTED')),
    );
    setBadge('inbox', new Set(unread.map((item) => item.notificationId)).size);
  }, [history, premium]);
  const updates =
    'items' in history
      ? Array.from(
          new Map(
            history.items
              .filter((item) => titles.has(item.type))
              .map((item) => [item.notificationId, item]),
          ).values(),
        )
      : [];
  return (
    <div ref={region} tabIndex={-1} aria-label="Inbox history" role="region">
      {!online && <OfflineState />}
      {history.status === 'loading' ? (
        <LoadingState
          label={
            premium
              ? 'Checking event suggestions and updates…'
              : 'Checking for updates…'
          }
        />
      ) : (
        <>
          <section
            aria-live="polite"
            aria-label="Booking and membership updates"
          >
            {history.status === 'ready' && !updates.length && !premium && (
              <EmptyState
                title="No updates yet."
                action={
                  <a
                    className="rs-button rs-button--primary"
                    href="/search"
                    onClick={(event) => onSearch?.(event, '/search')}
                  >
                    Find a room
                  </a>
                }
              >
                Booking and membership updates appear here.
              </EmptyState>
            )}
            {updates.map((item) => {
              const expiry = item.type === 'MEMBERSHIP_EXPIRED';
              const href = expiry ? '/account/premium' : '/trips';
              return (
                <article key={item.notificationId} className="rs-stay-panel">
                  <h2>{titles.get(item.type)}</h2>
                  {item.read === false && <span>Unread </span>}
                  {item.createdAt && (
                    <time dateTime={item.createdAt}>
                      {new Date(item.createdAt).toLocaleString()}
                    </time>
                  )}
                  <p>
                    <a href={href} onClick={(event) => onSearch?.(event, href)}>
                      {expiry ? 'View membership' : 'View Trips'}
                    </a>
                  </p>
                </article>
              );
            })}
          </section>
          {history.status === 'failed' ? (
            <ErrorState
              title="Could not refresh your Inbox."
              action={
                <button
                  className="rs-button rs-button--primary"
                  type="button"
                  onClick={() => {
                    region.current?.focus();
                    retry((n) => n + 1);
                  }}
                >
                  Try again
                </button>
              }
            >
              {history.items.length > 0 &&
                'Showing updates from the last successful read.'}
            </ErrorState>
          ) : history.status === 'refreshing' ? (
            <LoadingState label="Refreshing Inbox…" rows={2} />
          ) : (
            premium && (
              <EventSuggestionInbox
                notifications={history.items}
                onSearch={onSearch}
              />
            )
          )}
        </>
      )}
    </div>
  );
}
