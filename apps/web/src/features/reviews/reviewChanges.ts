import type { Review } from './model';

export type ReviewChange = {
  action: 'created' | 'updated' | 'archived';
  bookingId: string;
  reviewId: string;
};
export type ReviewReceipt = ReviewChange & { review?: Review };

/** Live subscribers for one login; no receipt history survives a view unmount. */
export class ReviewChanges {
  private listeners = new Set<(receipt: ReviewReceipt) => void>();
  subscribe = (listener: (receipt: ReviewReceipt) => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };
  publish(receipt: ReviewReceipt) {
    this.listeners.forEach((listener) => listener(receipt));
  }
}

function compareInstants(left: string, right: string) {
  const millis = Date.parse(left) - Date.parse(right);
  if (millis) return millis;
  const a = (left.match(/\.(\d+)/)?.[1] ?? '').slice(3);
  const b = (right.match(/\.(\d+)/)?.[1] ?? '').slice(3);
  const width = Math.max(a.length, b.length);
  if (a.padEnd(width, '0') !== b.padEnd(width, '0'))
    return a.padEnd(width, '0') > b.padEnd(width, '0') ? 1 : -1;
  return 0;
}

// Match the persistence keyset order, including sub-millisecond PostgreSQL precision.
function newestFirst(left: Review, right: Review) {
  const time = compareInstants(right.createdAt, left.createdAt);
  if (time) return time;
  const id = left.reviewId.toLowerCase();
  const other = right.reviewId.toLowerCase();
  return id === other ? 0 : id > other ? -1 : 1;
}

/** Keep acknowledged outcomes over older pages; explicit Refresh discards this overlay. */
export function reconcileReviews(
  rows: readonly Review[],
  receipts: ReadonlyMap<string, ReviewReceipt>,
): Review[] {
  const result = rows.flatMap((row) => {
    const receipt = receipts.get(row.reviewId.toLowerCase());
    if (receipt?.action === 'archived') return [];
    const known = receipt?.review;
    return [
      known && compareInstants(row.updatedAt, known.updatedAt) <= 0
        ? known
        : row,
    ];
  });
  const present = new Set(result.map((row) => row.reviewId.toLowerCase()));
  for (const [id, receipt] of receipts) {
    if (!receipt.review || receipt.action === 'archived' || present.has(id))
      continue;
    const index = result.findIndex(
      (row) => newestFirst(receipt.review!, row) < 0,
    );
    result.splice(index < 0 ? result.length : index, 0, receipt.review);
    present.add(id);
  }
  return result;
}
