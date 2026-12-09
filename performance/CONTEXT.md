# Customer Portal performance tests

One job: load the running stack with k6 and judge it against the thresholds below.

## Inputs

- Working: a running packaged stack ([local run](../BOOTSTRAP.md#run-the-portal-on-one-device)) or an open PR number for the GitHub run.
- Reference: [portal.k6.js](portal.k6.js) and [compose.performance.yml](../infra/compose.performance.yml).

## Process

1. The k6 container targets the eight local Compose endpoints by their internal DNS names. Every iteration chooses one endpoint in round-robin order and checks the web page title or the readiness response of the selected Java process.
2. Run the stress profile with the stack up. Set ROOMSCANNER_PERF_MODE to smoke for a shorter run.

   ```powershell
   docker compose --env-file infra/.env.dev -f infra/compose.dev.yml -f infra/compose.performance.yml run --rm --no-deps loadgen
   ```

3. To run stress in GitHub, open [Customer Portal PR validation](../.github/workflows/pr-validation.yml) on the default branch, choose the stress suite and enter the open PR number after component CI passes.

| Profile | Arrival rate | Duration | Per-component p95 |
|---|---:|---:|---:|
| Smoke | 16 requests per second | 15 seconds | Under 1,500 ms |
| Stress | Ramps through 40, 80 and 150 requests per second | About 4 minutes | Under 750 ms |

These are starter thresholds for a single-device development stack. Expand the scenarios to authenticated search and booking as those operations are implemented, then calibrate on the target test environment.

## Outputs

The k6 summary. The CI wrapper saves the raw output and JSON summary in perf-results, and the GitHub run uploads them without setting a required merge status.

## Check

The run passes when both profiles stay under 1% HTTP failures, reach at least 99% valid response checks for each component and across the run, meet the p95 above, and drop no iterations.
