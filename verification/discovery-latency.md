# Discovery timing and recovery evidence

[Customer #85](https://github.com/ISYS3462-Squad10HN/customer/issues/85) · CP-SEARCH-S01–S03/M02 · INT-U02/U03

Use one sample per logical browse operation. Start a monotonic clock at first dispatch. Stop at the caller's final result or timeout. Include automatic retries in elapsedMs and attempts. A manual retry starts a new sample. Keep observing replies after the caller returns. Capture the final cache and UI effects, including discarded late replies.

## Run locally

From the repository root with the pinned Node version, run `node --test verification/discovery-latency.test.mjs`. Save this synthetic example outside the repository and run `node verification/discovery-latency.mjs <file.json>` with the actual path.

```json
[
  {
    "id": 1, "source": "PMS", "evidence": "synthetic", "operation": "search",
    "elapsedMs": 2000, "attempts": 1, "outcome": "timeout",
    "replies": [
      { "atMs": 2100, "matches": true, "current": false, "duplicate": false, "applied": false, "cached": false }
    ]
  },
  {
    "id": 2, "source": "PMS", "evidence": "synthetic", "operation": "search",
    "elapsedMs": 150, "attempts": 1, "outcome": "results",
    "replies": [
      { "atMs": 140, "matches": true, "current": true, "duplicate": false, "applied": true, "cached": false }
    ]
  }
]
```

Expect two samples, one timeout, one discarded reply and one success. All-call p95 is 2000 ms and success p95 is 150 ms. These values illustrate the calculation only.

## Collect partner evidence

- Assign a unique positive integer id. Record PP or PMS as source, search, rooms or detail as operation, and synthetic or partner as evidence. Use partner only for verified real traffic. Keep credentials, raw IDs, payloads and customer queries out of the file.
- Record each reply's atMs relative to first dispatch. matches means the authenticated source, correlation and requested scope all match. current means the request is still active for that view. duplicate marks a repeated reply. applied means the reply determined the caller's outcome. cached means a success cache entry was written.
- Use results or empty for completed catalogue calls, missing for definitive detail absence, timeout for a deadline, and unavailable for other dependency failures. A timeout with no replies uses an empty array. Never turn silence into empty.
- Repeat with a delayed first reply, a mismatched correlation, a duplicate, a market change and a retry. Verify the approved retry count and timing against the broker trace. The checker counts retries and validates supplied observations. It cannot authenticate their origin or observe missing events.
- Attach the aggregate to #85 with environment, service commits, contract revisions, run window, sample sizes, retry policy and measurement uncertainty. Keep fault injection separate. Report each route independently. Percentiles use nearest rank. All-call timings include failures. A null success distribution means no successful sample.
- [Customer #40](https://github.com/ISYS3462-Squad10HN/customer/issues/40) proposes a two-second total PMS browse budget. Count observations strictly above it. An exact-boundary timeout still counts as a failure. Do not apply this proposal to PP, the browser's ten-second guard, payment or booking. Agree any policy change with the owners after measurement.
