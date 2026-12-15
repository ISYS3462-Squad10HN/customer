/** Membership from GET /memberships/me (CP-SUB-S01, CP-SUB-S02). */
export type Membership = {
  tier: 'STANDARD' | 'PREMIUM';
  status: 'ACTIVE' | 'EXPIRED';
  startedAt: string | null;
  validUntil: string | null;
};

export function membershipView(membership: Membership, now: number) {
  if (
    !Number.isFinite(now) ||
    (membership.tier !== 'PREMIUM' && membership.tier !== 'STANDARD') ||
    (membership.status !== 'ACTIVE' && membership.status !== 'EXPIRED')
  ) {
    return null;
  }

  const start = Date.parse(membership.startedAt ?? '');
  const end = Date.parse(membership.validUntil ?? '');
  const hasPeriod = Number.isFinite(start) && start < end;
  const expired =
    membership.status === 'EXPIRED' ||
    (membership.tier === 'PREMIUM' && hasPeriod && now >= end);
  const premium = membership.tier === 'PREMIUM' && !expired;

  if (premium && (!hasPeriod || now < start)) {
    return null;
  }

  return {
    tier: premium ? 'Premium' : 'Standard',
    expired,
    allowsEvents: premium,
    period: hasPeriod && (premium || expired) ? { start, end } : null,
  };
}
