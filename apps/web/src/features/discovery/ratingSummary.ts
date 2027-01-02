const ratingSources = ['SQUAD-9', 'SQUAD-10'] as const;
type RatingSource = (typeof ratingSources)[number];

export type RatingSummary = {
  overallAverage: number | null;
  reviewCount: number | null;
  asOf: string | null;
  missingSources: RatingSource[];
};

export function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value && typeof value === 'object' && !Array.isArray(value));
}

export function validTimestamp(value: unknown): value is string {
  if (typeof value !== 'string') return false;
  const match =
    /^((?:[1-9]\d{3})-\d{2}-\d{2})T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?(?:Z|[+-](?:[01]\d|2[0-3]):[0-5]\d)$/.exec(
      value,
    );
  if (!match || !Number.isFinite(Date.parse(value))) return false;
  const day = Date.parse(match[1]!);
  return (
    Number.isFinite(day) &&
    new Date(day).toISOString().slice(0, 10) === match[1]
  );
}

function validScore(value: unknown): value is number {
  return (
    typeof value === 'number' &&
    Number.isFinite(value) &&
    value >= 1 &&
    value <= 5 &&
    Number(value.toFixed(1)) === value
  );
}

// Missing or malformed optional metadata must not disqualify real room listings.
export function readRatingSummary(value: unknown): RatingSummary | undefined {
  if (!isRecord(value)) return;
  const { overallAverage, reviewCount, asOf, missingSources } = value;
  if (
    !Array.isArray(missingSources) ||
    !missingSources.every((source): source is RatingSource =>
      ratingSources.some((known) => source === known),
    ) ||
    new Set(missingSources).size !== missingSources.length
  )
    return;

  if (missingSources.length === ratingSources.length) {
    if (overallAverage === null && reviewCount === null && asOf === null)
      return { overallAverage, reviewCount, asOf, missingSources };
    return;
  }

  if (
    typeof reviewCount !== 'number' ||
    !Number.isSafeInteger(reviewCount) ||
    reviewCount < 0 ||
    !validTimestamp(asOf)
  )
    return undefined;
  if (reviewCount === 0 && overallAverage === null)
    return { overallAverage, reviewCount, asOf, missingSources };
  if (reviewCount > 0 && validScore(overallAverage))
    return { overallAverage, reviewCount, asOf, missingSources };
  return undefined;
}
