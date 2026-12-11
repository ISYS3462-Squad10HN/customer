# Customer Portal CI improvement audit

Scope: hosted Customer Portal PR checks, manual E2E, and the component release workflow. This is not a Provider Portal or PMS audit and does not certify the production stack. Keep the Java version migration separate.

## What the current runs show

| Sample | Observed |
| --- | --- |
| [Docs-only #175](https://github.com/ISYS3462-Squad10HN/customer/actions/runs/48540580484) | The planner and required gate ran; application jobs were intentionally skipped. Roughly 15 seconds of aggregate runner log time. |
| [All-Java #170](https://github.com/ISYS3462-Squad10HN/customer/actions/runs/48471747377) | 8 Maven cache misses; approximately 11m38s of aggregate runner log time and 5m04s from first to last logged job. Eight Java image archives total ~1.43 GB; scan job ~97 seconds. |
| [Java 25 #176](https://github.com/ISYS3462-Squad10HN/customer/actions/runs/48572103366) | Cold caches; Commerce stopped on Central HTTP 429 for the Spring Boot parent POM, then passed on retry. Nine image archives total ~1.52 GB. Raw test and dependency evidence was only ~1.2 MB. The scan fetched about 1.09 GiB of vulnerability/Java database downloads and took ~90 seconds. |

Runner-log times exclude queue time and are not billed minutes. The samples illustrate where to measure, not a guaranteed savings estimate.

## Ordered changes

1. **Reduce cold Maven starts.** This PR restores earlier same-component caches on a changed POM, then tries a shared seed created only on protected main. The seed runs when dependency inputs change, not on every PR. Maven still resolves required versions; a restore isn't a test result. Preserve all existing format, test, coverage, SBOM, and image checks. A first miss is normal until main publishes a seed. Compare total time across cold, fallback and exact runs, including seed cost. Track cache-hit class and Central 429 separately.
2. **Make review evidence readable.** This PR adds the exact PR/base/tested SHAs and planned-versus-actual gates to the run summary, including failed runs. Next, show Java/Vitest test counts and coverage summaries, annotate a bounded list of uncovered lines, and add a compact JSON/Markdown E2E record (HTTPS, Eureka routing, failover and data isolation). Record checks actually run, input mode and image reuse/rebuild. Keep synthetic data and secrets out. Success reports should survive longer than the 7-day image archives, within repository retention policy. Add scan counts, digest, database age and whether fixable critical findings blocked the run.
3. **Tighten planner scope with regression tests.** Keep docs-only checks lean. On repeat workflow-only changes, test narrower ownership for bootstrap, manual validation and release workflows, while keeping full coverage for shared CI logic and unknown changes. Do not relax required gates or path selection for genuine shared Maven/contract inputs. Add a cheap Compose config check for Compose and runtime-overlay changes, which currently can pass the planner alone; require exact-revision disposable E2E when behavior changes. Retire the one-time bootstrap check only after confirming its original evidence is recorded and today's disposable test covers its purpose.
4. **Reuse images before rebuilding the whole stack.** The manual E2E already validates and reuses selected PR images; it rebuilds unselected components from source. Pilot digest-pinned, trusted-main images only when all relevant build inputs match the tested revision. Otherwise build from source. Never substitute a previous PR image for an exact-head result or promote untrusted PR artifacts to release. Compare wall time, runner time and transferred bytes; retain current tests, scanning and checksum gates.
5. **Benchmark scan and release costs before re-architecting.** Measure warm Trivy database restore vs normal registry fetch and compare scanning built images in place against the current single scan runner; a separate database download in each matrix job could cost more. Preserve signed-off scan policy and record DB freshness. Keep the digest reuse and rollback path in releases; report which digest ran, whether it was reused, readiness and rollback. Do not publish or deploy just to test CI.

## Acceptance evidence for the cache change

- Hosted PR: selected modules resolve correct versions, pass all required gates, and show their observed restore class.
- Trusted main after merge: a seed is saved for the reviewed dependency graph. On a separate PR, verify fallback reuse, then an exact restore on repeat when inputs stay the same.
- Compare before/after runner-log duration and minute consumption (where billing is visible), including seed work. A lower 429 rate requires multiple comparable samples.
