import type { ReactNode } from 'react';
import '../src/app/styles.css';
import '../src/shared/ui/stay-page.css';
import './stay-preview.css';

/** Keep sample controls out of the portal's production routes. */
export function StayPreview({
  children,
  label,
}: {
  children: ReactNode;
  label: string;
}) {
  return (
    <div className="rs-stay rs-stay-content stay-preview">
      <header className="stay-preview__bar">
        <div>
          <strong>RoomScanner</strong>
          <span>{label}</span>
        </div>
      </header>
      <main>{children}</main>
    </div>
  );
}
