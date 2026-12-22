import { useId, useMemo, useRef } from 'react';
import type { ReactNode } from 'react';
import { useLiquidTransition } from '../headless/useLiquidTransition';
import type { LiquidTargets } from '../headless/useLiquidTransition';
import { liquidFrame } from '../headless/liquidPanel';
import { AuthIllustration } from './AuthIllustration';
import './auth-layout.css';

export type AuthSide = 'signIn' | 'register';

const initial = { signIn: liquidFrame(0), register: liquidFrame(1) };

/**
 * A two-panel card shared by the account pages. Sign-in shows the scene first and the
 * form on the teal side; registration swaps them. The card stays mounted between the
 * two addresses, so the teal panel pours across it instead of the page reloading.
 * Each form keeps its own state and behaviour; this only decides which one is on show.
 */
export function AuthLayout({
  side,
  forms,
}: {
  side: AuthSide;
  forms: Record<AuthSide, ReactNode>;
}) {
  const gradient = useId();
  const card = useRef<HTMLDivElement>(null);
  const panel = useRef<SVGPathElement>(null);
  const wave = useRef<SVGPathElement>(null);
  const targets = useMemo<LiquidTargets>(() => ({ card, panel, wave }), []);
  const shown: AuthSide =
    useLiquidTransition(side === 'register' ? 1 : 0, targets) === 1
      ? 'register'
      : 'signIn';
  const leaving = shown !== side;

  return (
    <div className="auth-layout">
      <div className="auth-layout__card" ref={card} data-side={shown}>
        <svg
          className="auth-layout__liquid"
          viewBox="0 0 100 100"
          preserveAspectRatio="none"
          aria-hidden="true"
          focusable="false"
        >
          <defs>
            <linearGradient id={gradient} x1="0" y1="0" x2="1" y2="1">
              <stop offset="0" stopColor="#0b5e57" />
              <stop offset="1" stopColor="#063b37" />
            </linearGradient>
          </defs>
          <path
            className="auth-layout__wave"
            ref={wave}
            d={initial[side].wave}
          />
          <path
            className="auth-layout__panel"
            ref={panel}
            d={initial[side].panel}
            fill={`url(#${gradient})`}
          />
        </svg>
        <div className="auth-layout__art">
          <AuthIllustration />
        </div>
        {/* The outgoing form is still visible for a moment but no longer usable. */}
        <div className="auth-layout__form" inert={leaving} aria-busy={leaving}>
          <div key={shown} className="auth-layout__form-inner">
            {forms[shown]}
          </div>
        </div>
      </div>
    </div>
  );
}
