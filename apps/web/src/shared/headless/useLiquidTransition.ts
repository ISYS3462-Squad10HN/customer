import { useLayoutEffect, useRef, useState } from 'react';
import type { RefObject } from 'react';
import { easeInOut, formPresence, liquidFrame } from './liquidPanel';

/** The whole trip, from one side across the card to the other. */
export const LIQUID_DURATION_MS = 560;
/** Narrow screens fade the form in place instead of pouring the panel. */
export const COMPACT_DURATION_MS = 360;
export const COMPACT_QUERY = '(max-width: 47.99rem)';

export type LiquidTargets = {
  card: RefObject<HTMLElement | null>;
  panel: RefObject<SVGPathElement | null>;
  wave: RefObject<SVGPathElement | null>;
};

const matches = (query: string) =>
  typeof matchMedia === 'function' && matchMedia(query).matches;

function paint(targets: LiquidTargets, progress: number, speed: number) {
  const frame = liquidFrame(progress, speed);
  targets.panel.current?.setAttribute('d', frame.panel);
  targets.wave.current?.setAttribute('d', frame.wave);
  const card = targets.card.current;
  if (!card) return;
  const { opacity, shift } = formPresence(progress);
  card.style.setProperty('--auth-form-opacity', String(opacity));
  card.style.setProperty('--auth-form-shift', `${shift}px`);
  card.style.setProperty(
    '--auth-wave-opacity',
    String(Math.min(1, Math.abs(speed))),
  );
}

/**
 * Moves the panel towards `side` (0 or 1). Returns the side whose content should be on
 * show and whether a trip is still running. Content changes only while the panel covers
 * the card. A new target during a trip turns back from where the panel is, so quick
 * switching and Back or Forward never jump. Reduced motion, or a browser without
 * animation frames, goes straight there.
 */
export function useLiquidTransition(side: 0 | 1, targets: LiquidTargets) {
  const [shown, setShown] = useState<0 | 1>(side);
  const [moving, setMoving] = useState(false);
  const progress = useRef<number>(side);
  const shownRef = useRef<0 | 1>(side);
  const frame = useRef(0);
  const beforeSwap = useRef<number | null>(null);
  const resize = useRef<Animation | null>(null);

  useLayoutEffect(() => {
    const show = (next: 0 | 1) => {
      if (next === shownRef.current) return;
      beforeSwap.current =
        targets.card.current?.getBoundingClientRect().height ?? null;
      shownRef.current = next;
      setShown(next);
    };

    const from = progress.current;
    const distance = Math.abs(side - from);
    const still =
      distance === 0 ||
      matches('(prefers-reduced-motion: reduce)') ||
      typeof requestAnimationFrame !== 'function';
    if (still) {
      progress.current = side;
      paint(targets, side, 0);
      show(side);
      setMoving(false);
      return;
    }
    // Hold the current shape until the first frame, so the panel never flashes ahead.
    paint(targets, from, 0);
    setMoving(true);

    const duration =
      (matches(COMPACT_QUERY) ? COMPACT_DURATION_MS : LIQUID_DURATION_MS) *
      distance;
    let started: number | undefined;
    let last = from;
    let lastTime: number | undefined;
    const step = (now: number) => {
      started ??= now;
      const t = Math.min(1, (now - started) / duration);
      const value = from + (side - from) * easeInOut(t);
      const speed =
        lastTime && now > lastTime
          ? ((value - last) * 1000) / (now - lastTime)
          : 0;
      last = value;
      lastTime = now;
      progress.current = value;
      paint(targets, value, t < 1 ? speed : 0);
      show(value < 0.5 ? 0 : 1);
      if (t < 1) frame.current = requestAnimationFrame(step);
      else setMoving(false);
    };
    frame.current = requestAnimationFrame(step);
    return () => cancelAnimationFrame(frame.current);
  }, [side, targets]);

  // The two forms differ in height. While the panel covers the card, ease between them.
  useLayoutEffect(() => {
    const card = targets.card.current;
    const before = beforeSwap.current;
    beforeSwap.current = null;
    resize.current?.cancel();
    resize.current = null;
    if (!card || before === null || typeof card.animate !== 'function') return;
    const after = card.getBoundingClientRect().height;
    if (
      Math.abs(after - before) < 2 ||
      matches('(prefers-reduced-motion: reduce)')
    )
      return;
    resize.current = card.animate(
      [
        { height: `${before}px`, minBlockSize: '0px' },
        { height: `${after}px`, minBlockSize: '0px' },
      ],
      {
        duration: matches(COMPACT_QUERY) ? 180 : 240,
        easing: 'cubic-bezier(0.22, 0.68, 0.26, 1)',
      },
    );
  }, [shown, targets]);

  useLayoutEffect(() => () => resize.current?.cancel(), []);

  return { shown, moving };
}
