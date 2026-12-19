import { useEffect, useState } from 'react';

const maxTimeout = 2_147_483_647;

export function useMembershipTime(end: number, start = 0, now?: number) {
  const [liveTime, setLiveTime] = useState(Date.now);
  const [previousEnd, setPreviousEnd] = useState(end);
  // Refresh before children can use the old clock for a replacement entitlement.
  // Object.is also treats two missing or invalid dates (NaN) as unchanged.
  if (!Object.is(previousEnd, end)) {
    setPreviousEnd(end);
    setLiveTime(Date.now);
  }
  useEffect(() => {
    if (now !== undefined || !Number.isFinite(start) || !(start < end)) return;

    let timeout: number | undefined;
    function updateTime() {
      window.clearTimeout(timeout);
      const current = Date.now();
      setLiveTime(current);
      const boundary = current < start ? start : end;
      if (boundary > current) {
        timeout = window.setTimeout(
          updateTime,
          Math.min(boundary - current, maxTimeout),
        );
      }
    }

    updateTime();
    window.addEventListener('focus', updateTime);
    document.addEventListener('visibilitychange', updateTime);
    return () => {
      window.clearTimeout(timeout);
      window.removeEventListener('focus', updateTime);
      document.removeEventListener('visibilitychange', updateTime);
    };
  }, [start, end, now]);

  return now ?? liveTime;
}
