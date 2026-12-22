import { useCallback, useEffect, useState } from 'react';
import type { Membership } from './membership';

type Account =
  | { status: 'loading' | 'unavailable' }
  | { status: 'ready'; membership: Membership };

function instant(value: unknown) {
  if (value === null) return true;
  if (
    typeof value !== 'string' ||
    !/^\d{4}-\d\d-\d\dT(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d+)?(?:Z|[+-](?:[01]\d|2[0-3]):[0-5]\d)$/.test(
      value,
    )
  )
    return false;
  // Date.parse can roll an impossible day into the next month. Compare the
  // written date before the offset can legitimately move it across midnight.
  const date = value.slice(0, 10);
  const midnight = Date.parse(date + 'T00:00:00Z');
  return (
    Number.isFinite(midnight) &&
    new Date(midnight).toISOString().slice(0, 10) === date &&
    Number.isFinite(Date.parse(value))
  );
}

function parse(value: unknown): Account {
  if (
    value &&
    typeof value === 'object' &&
    'startedAt' in value &&
    instant(value.startedAt) &&
    'validUntil' in value &&
    instant(value.validUntil)
  ) {
    const membership = value as Membership;
    if (
      (membership.status === 'ACTIVE' || membership.status === 'EXPIRED') &&
      (membership.tier === 'STANDARD' ||
        (membership.tier === 'PREMIUM' &&
          Date.parse(membership.startedAt ?? '') <
            Date.parse(membership.validUntil ?? '')))
    )
      return { status: 'ready', membership };
  }
  return { status: 'unavailable' };
}

type Get = (path: string, signal: AbortSignal) => Promise<Response>;

export function useMembership(key: string | undefined, get: Get) {
  const [attempt, setAttempt] = useState(0);
  const refresh = useCallback(() => setAttempt((n) => n + 1), []);
  const [result, setResult] = useState<{
    key: string;
    attempt: number;
    account: Account;
  }>();

  useEffect(() => {
    if (!key) return;
    const controller = new AbortController();
    const { signal } = controller;
    async function load() {
      let account: Account = { status: 'unavailable' };
      try {
        const response = await get('/api/memberships/me', signal);
        if (response.status === 200) account = parse(await response.json());
      } catch {
        // A failed lookup cannot establish Standard or Premium membership.
      }
      if (!signal.aborted && key) setResult({ key, attempt, account });
    }
    void load();
    return () => controller.abort();
  }, [key, attempt, get]);

  // Never expose a previous account while the replacement request is starting.
  const account: Account =
    result && result.key === key && result.attempt === attempt
      ? result.account
      : { status: 'loading' };
  return { account, refresh };
}
