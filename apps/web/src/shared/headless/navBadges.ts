// Counts shown on primary navigation links. Features publish; the shell reads.
const counts = new Map<string, number>();
const listeners = new Set<() => void>();

export function badgeCount(id: string) {
  return counts.get(id) ?? 0;
}

export function setBadge(id: string, count: number) {
  const next = Math.max(0, Math.floor(count));
  if (badgeCount(id) === next) return;
  counts.set(id, next);
  listeners.forEach((listener) => listener());
}

export function subscribeBadges(listener: () => void) {
  listeners.add(listener);
  return () => void listeners.delete(listener);
}

/** Counts belong to one login; drop them when it ends. */
export function clearBadges() {
  counts.clear();
  listeners.forEach((listener) => listener());
}
