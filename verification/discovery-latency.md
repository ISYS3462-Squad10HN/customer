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

## Offline replay on 27 December 2026 ICT

On Customer [0ae23488](https://github.com/ISYS3462-Squad10HN/customer/commit/0ae234881558da07b34a37266ee387dee4c5323e) and Node 26.15.1, the existing eight checker tests passed. The JSON example yielded two synthetic PMS search samples: one result, one timeout, zero retries and one discarded reply. All-call p50/p95/max were 150/2,000/2,000 ms, and success p50/p95/max were 150/150/150 ms. The count strictly above 2,000 ms was zero. The Discovery web tests exercised a late page after a market change and retryable 503 followed by a genuine empty result. These fixture values and outcomes describe the replay.

On protected main [105c9b4e](https://github.com/ISYS3462-Squad10HN/customer/commit/105c9b4e314865861afba603f92c1503cefdee77), all eight offline checker tests passed on Node 26.15.1. The JSON example reported the synthetic counts and distributions above.

## Blank acceptance record (#85)

Use this with [the #85 checklist](https://github.com/ISYS3462-Squad10HN/customer/issues/85) and the [#81 cases DSC-02/04/07/08](81-staging-acceptance-package.md#deployment-account-access-and-discovery). Fill the local CP–PP and shared CP–PMS columns from separate runs. Keep normal samples separate from injected faults. CP-SEARCH-S01–S03/M02 and INT-U02/U03 trace to [Customer SRS v1.2 §3](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1), [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1) and the [requirements coverage](../docs/design/Requirements-Coverage.md).

| Run inputs | Fill in |
| --- | --- |
| Run and owners | Run ID, UTC/ICT window, environment alias, Nam, Vinh (independent review), actual PP/PMS operator |
| Builds and route | Customer and PP/PMS revisions and running digests, adopted operation refs, enabled mode, market/listing aliases, signed Testing receipt where applicable |
| Plan agreed before the run | Planned sample count per operation and scenario, concurrency and cadence, cold/warm cache conditions, approved fault and recovery window, maximum attempts and backoff |
| Measurement | Monotonic Discovery dispatch-to-final-result interval, clock resolution, agreed tolerance and uncertainty. Record per-attempt/leg or gateway/browser timings separately with their own start and stop boundaries. |
| Provenance | Verified partner or synthetic, evidence references, observation window after timeout/replacement, omitted samples and reasons |

### Outcome and UI records

Fill in observed counts and artifact links. Pair UI proof with sanitized caller and service evidence for the same case. Count a manual retry as a new sample.

| Case | Expected observation | CP–PP | CP–PMS |
| --- | --- | --- | --- |
| Normal success | 200 with expected rows or detail. One current matching reply accepted. UI shows that result. | Not run | Not run |
| Completed empty search | 200 with empty items and “No rooms found”. Record a definitive 404 detail miss separately. | Not run | Not run |
| Unavailable and recovery | 503 `SEARCH_UNAVAILABLE` and Retry search. No fallback or success cache write. An approved same-source retry succeeds after recovery. | Not run | Not run |
| Timeout and bounded retry | Record the deadline, attempts and status. UI shows retryable failure. An exact-boundary timeout counts as failure. No success cache write. | Not run | Not run |
| Late, mismatched or duplicate reply | Show the newer UI result after a query change or retry. Record each discarded reply and confirm it changes neither the current result nor the success cache. Keep each fault separate. | Not run | Not run |

### Sample summary and budget decision

Attach `node verification/discovery-latency.mjs <file.json>` output. Use one row per source, operation and cohort. Include failures in all-call statistics. Compare intervals that share the same measurement boundary.

| Route | Status | Operation, cohort and sample counts by outcome | All-call and success p50 / p95 / max (ms) | Attempts, retries, discarded replies | Agreed budget, tolerance, count above, decision |
| --- | --- | --- | --- | --- | --- |
| CP–PP | Not run | | | | |
| CP–PMS | Not run | | | | |

The [#40 proposal](https://github.com/ISYS3462-Squad10HN/customer/issues/40#issuecomment-7254002579) is 2,000 ms from Discovery dispatch for PMS browse. Record the checker's count strictly above 2,000 ms separately from comparison with the owner-agreed budget. The [Discovery configuration](../services/discovery-service/CONTEXT.md#exact-provider-search) gives enabled JP/KR EXACT search 8.7 s for the Kafka attempts, 9 s at Discovery, 9.5 s at the gateway and 10 s at the browser. Enabled PMS shares 1.85 s across its transport calls within a 2 s Discovery budget. The standard gateway and browser guards are 5 s and 10 s. These values are configured or proposed budgets. Both partner distributions remain **Not run**.
