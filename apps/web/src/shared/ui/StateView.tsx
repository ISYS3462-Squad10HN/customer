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

/** Skeleton rows with a shimmer; the label is read once by assistive tech. */
export function LoadingState({
  label,
  rows = 3,
}: {
  label: string;
  rows?: number;
}) {
  return (
    <div className="rs-skeleton" role="status" aria-busy="true">
      <span className="rs-visually-hidden">{label}</span>
      {Array.from({ length: rows }, (_, row) => (
        <span key={row} className="rs-skeleton__line" aria-hidden="true" />
      ))}
    </div>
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
