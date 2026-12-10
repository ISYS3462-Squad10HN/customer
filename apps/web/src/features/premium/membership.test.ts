import { describe, expect, test } from 'vitest';
import { membershipView } from './membership';
import type { Membership } from './membership';

const premium = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: '2026-11-20T09:00:00Z',
  validUntil: '2027-11-20T09:00:00Z',
} satisfies Membership;
const start = Date.parse(premium.startedAt);
const end = Date.parse(premium.validUntil);

describe('Premium entitlement display', () => {
  test.each([start, end - 1])(
    'allows events inside the confirmed period (%s)',
    (now) => {
      expect(membershipView(premium, now)).toEqual({
        tier: 'Premium',
        expired: false,
        allowsEvents: true,
        period: { start, end },
      });
    },
  );

  test.each([end, end + 1])(
    'restores Standard access at and after expiry (%s)',
    (now) => {
      expect(membershipView(premium, now)).toEqual({
        tier: 'Standard',
        expired: true,
        allowsEvents: false,
        period: { start, end },
      });
    },
  );

  test('retains expired dates on the Standard snapshot returned by Commerce', () => {
    const expired: Membership = {
      ...premium,
      tier: 'STANDARD',
      status: 'EXPIRED',
    };

    expect(membershipView(expired, end + 1)).toEqual({
      tier: 'Standard',
      expired: true,
      allowsEvents: false,
      period: { start, end },
    });
  });

  test('recognizes a Standard account without a Premium history', () => {
    expect(
      membershipView(
        {
          tier: 'STANDARD',
          status: 'ACTIVE',
          startedAt: null,
          validUntil: null,
        },
        start,
      ),
    ).toEqual({
      tier: 'Standard',
      expired: false,
      allowsEvents: false,
      period: null,
    });
  });

  test.each([null, 'invalid', premium.startedAt])(
    'rejects an invalid Premium end date (%s)',
    (validUntil) => {
      expect(membershipView({ ...premium, validUntil }, start)).toBeNull();
    },
  );

  test('rejects a Premium period that has yet to start', () => {
    expect(membershipView(premium, start - 1)).toBeNull();
  });
});
