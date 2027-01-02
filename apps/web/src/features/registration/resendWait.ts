import { useEffect, useState } from 'react';

const waitMs = 20_000;

// Kept in memory for this tab, so the wait continues from the sign-up page to the sign-in page. It
// only spaces the clicks: Identity limits the requests.
const sentAt = new Map<string, number>();
const key = (email: string) => email.trim().toLowerCase();

/** Starts the wait for this address. Call it when Identity accepted a request for an email. */
export function activationRequested(email: string) {
  // Not the wall clock, which the customer or the system can change during the wait.
  sentAt.set(key(email), performance.now());
}

/** Whole seconds until another activation email may be requested, 0 when it may be now. */
export function secondsUntilResend(email: string) {
  const sent = sentAt.get(key(email));
  if (sent === undefined) return 0;
  return Math.max(0, Math.ceil((sent + waitMs - performance.now()) / 1000));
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
  return {
    seconds,
    /** Checks again at the click: a browser slows timers down in a background tab. */
    mayResend() {
      if (secondsUntilResend(email) === 0) return true;
      setTick((tick) => tick + 1);
      return false;
    },
  };
}
