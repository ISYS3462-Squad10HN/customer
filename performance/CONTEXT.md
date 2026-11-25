# Customer Portal performance tests

The k6 container targets the eight local Compose endpoints by their internal DNS names. Every iteration chooses one endpoint in round-robin order. It checks the title of the web page or the readiness response of the selected Java process.

| Profile | Arrival rate | Duration | Per-component p95 |
|---|---:|---:|---:|
| Smoke | 16 requests per second | 15 seconds | Under 1,500 ms |
| Stress | Ramps through 40, 80 and 150 requests per second | About 4 minutes | Under 750 ms |

Both profiles also require under 1% HTTP failures and at least 99% valid response checks for each component and across the run. Any dropped iteration fails the test. These are starter thresholds for a single-device development stack. Expand the scenarios to authenticated search and booking as those operations are implemented, then calibrate on the target test environment.

With the packaged stack running, execute the stress profile:

```powershell
docker compose --env-file infra/.env.dev -f infra/compose.dev.yml -f infra/compose.performance.yml run --rm --no-deps loadgen
```

Set ROOMSCANNER_PERF_MODE to smoke for a shorter run. The CI wrapper saves the raw output and JSON summary in perf-results. To run stress in GitHub, open [Customer Portal PR validation](../.github/workflows/pr-validation.yml) on the default branch, choose the stress suite and enter the open PR number after component CI passes. The run uploads its evidence without setting a required merge status.
