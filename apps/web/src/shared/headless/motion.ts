export function prefersReducedMotion() {
  return (
    typeof matchMedia === 'function' &&
    matchMedia('(prefers-reduced-motion: reduce)').matches
  );
}

/** Ease-out value for a count-up at `progress` (0–1); integers only, exact at the end. */
export function countAt(from: number, to: number, progress: number) {
  if (progress >= 1) return to;
  const eased = 1 - (1 - progress) ** 3;
  return Math.round(from + (to - from) * eased);
}

const LEAVE_FALLBACK_MS = 450;

/**
 * Slides an item out to the right; CSS collapses its row so the rest slide up.
 * Resolves when the exit finishes, so the caller removes it from state afterwards.
 */
export function leave(item: HTMLElement) {
  item.style.setProperty('--rs-leave-height', `${item.offsetHeight}px`);
  item.classList.add('rs-leaving');
  if (prefersReducedMotion()) return Promise.resolve();
  return new Promise<void>((resolve) => {
    const timer = setTimeout(resolve, LEAVE_FALLBACK_MS);
    const finish = (event: Event) => {
      // The slide ends first; wait for the collapse that lets the rest slide up.
      const name = (event as AnimationEvent).animationName;
      if (name && name !== 'rs-collapse') return;
      item.removeEventListener('animationend', finish);
      clearTimeout(timer);
      resolve();
    };
    item.addEventListener('animationend', finish);
  });
}

/**
 * Flies a small token from the pressed control to the nav item marked
 * `data-fly-target`, then bounces that target's badge. Decorative only.
 */
export function flyTo(source: Element, target: string) {
  const goal = document.querySelector<HTMLElement>(
    `[data-fly-target="${target}"]`,
  );
  if (!goal || prefersReducedMotion()) return false;
  const from = source.getBoundingClientRect();
  const to = goal.getBoundingClientRect();
  const token = document.createElement('span');
  token.className = 'rs-fly-token';
  token.setAttribute('aria-hidden', 'true');
  token.style.left = `${from.left + from.width / 2}px`;
  token.style.top = `${from.top + from.height / 2}px`;
  document.body.append(token);
  const dx = to.left + to.width / 2 - (from.left + from.width / 2);
  const dy = to.top + to.height / 2 - (from.top + from.height / 2);
  const flight = token.animate?.(
    [
      { transform: 'translate(-50%, -50%) scale(1)', opacity: 1 },
      {
        transform: `translate(calc(${dx / 2}px - 50%), calc(${dy / 2 - 60}px - 50%)) scale(0.8)`,
        opacity: 1,
      },
      {
        transform: `translate(calc(${dx}px - 50%), calc(${dy}px - 50%)) scale(0.4)`,
        opacity: 0.2,
      },
    ],
    { duration: 600, easing: 'cubic-bezier(0.2, 0.75, 0.25, 1)' },
  );
  const land = () => {
    token.remove();
    goal.classList.remove('rs-bounce');
    void goal.offsetWidth;
    goal.classList.add('rs-bounce');
  };
  if (flight) flight.onfinish = land;
  else land();
  return true;
}
