import { useEffect, useState } from 'react';

const waitMs = 20_000;

// Kept in memory for this tab, so the wait continues from the sign-up page to the sign-in page.
const sentAt = new Map<string, number>();
const key = (email: string) => email.trim().toLowerCase();

/** Starts the wait for this address. Call it when Identity accepted a request for an email. */
export function activationRequested(email: string, now = Date.now()) {
  sentAt.set(key(email), now);
}

/** Whole seconds until another activation email may be requested, 0 when it may be now. */
export function secondsUntilResend(email: string, now = Date.now()) {
  const sent = sentAt.get(key(email));
  if (sent === undefined) return 0;
  const left = sent + waitMs - now;
  // A clock that was set back must not extend the wait.
  return left <= 0 ? 0 : Math.ceil(Math.min(left, waitMs) / 1000);
}

/** The same number, counting down while the component is shown. */
export function useResendWait(email: string) {
  const [, setTick] = useState(0);
  const seconds = secondsUntilResend(email);
  useEffect(() => {
    if (seconds === 0) return;
    const timer = setTimeout(() => setTick((tick) => tick + 1), 1000);
    return () => clearTimeout(timer);
  });
  return seconds;
}
