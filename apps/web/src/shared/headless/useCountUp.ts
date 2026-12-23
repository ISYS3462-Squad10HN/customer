import { useEffect, useRef, useState } from 'react';
import { countAt, prefersReducedMotion } from './motion';

/** Counts from the last shown value to `target`; jumps straight there under reduced motion. */
export function useCountUp(target: number, durationMs = 600) {
  const [value, setValue] = useState(target);
  const shown = useRef(target);
  useEffect(() => {
    const from = shown.current;
    if (from === target || prefersReducedMotion()) {
      shown.current = target;
      setValue(target);
      return;
    }
    const start = performance.now();
    let frame = requestAnimationFrame(function step(now) {
      const next = countAt(from, target, (now - start) / durationMs);
      shown.current = next;
      setValue(next);
      if (next !== target) frame = requestAnimationFrame(step);
    });
    return () => cancelAnimationFrame(frame);
  }, [target, durationMs]);
  return value;
}
