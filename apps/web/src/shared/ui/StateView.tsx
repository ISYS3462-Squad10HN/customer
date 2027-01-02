import { useState } from 'react';
import type { ReactNode } from 'react';
import { TravelIllustration } from './TravelGraphics';
import './states.css';

type StateProps = { title: string; children?: ReactNode; action?: ReactNode };

/** Nothing to show yet: say why, then offer the one action that fixes it. */
export function EmptyState({ title, children, action }: StateProps) {
  return (
    <section className="rs-state rs-state--empty">
      <TravelIllustration state="empty" />
      <h2 className="rs-state__title">{title}</h2>
      {children && <p className="rs-state__body">{children}</p>}
      {action && <div className="rs-state__action">{action}</div>}
    </section>
  );
}

/**
 * The announcement of one loading area, in an element that stays on the page. Keep it
 * mounted and pass `loading` whenever the area reloads, so the same element speaks every
 * time. It sits outside any busy region, because assistive tech waits for a busy region
 * to finish before it reads what is inside.
 */
export function LoadingStatus({
  label,
  loading,
}: {
  label: string;
  loading: boolean;
}) {
  // VoiceOver skips a message identical to the previous one from the same element, even
  // after the element was emptied. Every other load ends with a no-break space, which is
  // not read.
  const [seen, setSeen] = useState({ loading, finished: 0 });
  if (seen.loading !== loading)
    setSeen({ loading, finished: seen.finished + (loading ? 0 : 1) });
  return (
    <span className="rs-visually-hidden" role="status">
      {!loading ? '' : seen.finished % 2 ? label + '\u00A0' : label}
    </span>
  );
}

/**
 * Skeleton rows with a shimmer, and their label in a status element outside the busy
 * rows. Mount it where the content will appear; when the content reloads in place, keep
 * it mounted and pass `loading`.
 */
export function LoadingState({
  label,
  rows = 3,
  loading = true,
}: {
  label: string;
  rows?: number;
  loading?: boolean;
}) {
  return (
    <>
      <LoadingStatus label={label} loading={loading} />
      {loading && (
        <div className="rs-skeleton" aria-busy="true" aria-hidden="true">
          {Array.from({ length: rows }, (_, row) => (
            <span key={row} className="rs-skeleton__line" />
          ))}
        </div>
      )}
    </>
  );
}

/** What failed, in plain words, and one safe next step. */
export function ErrorState({ title, children, action }: StateProps) {
  return (
    <section className="rs-state rs-state--error" role="alert">
      <h2 className="rs-state__title">{title}</h2>
      {children && <p className="rs-state__body">{children}</p>}
      {action && <div className="rs-state__action">{action}</div>}
    </section>
  );
}

export function SuccessState({ title, children, action }: StateProps) {
  return (
    <section className="rs-state rs-state--success" role="status">
      <span className="rs-state__tick rs-pulse" aria-hidden="true">
        ✓
      </span>
      <h2 className="rs-state__title">{title}</h2>
      {children && <p className="rs-state__body">{children}</p>}
      {action && <div className="rs-state__action">{action}</div>}
    </section>
  );
}

export function OfflineState({
  children = 'Reconnect to see the latest details. Anything you saw before stays here.',
}: {
  children?: ReactNode;
}) {
  return (
    <p className="rs-state rs-state--offline" role="status">
      <strong>You’re offline.</strong> {children}
    </p>
  );
}
