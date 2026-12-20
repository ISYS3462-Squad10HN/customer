# CI routing and image ownership

## Inputs

- The PR test merge commit and target branch SHA for component CI.
- The open PR number and suite for [manual PR validation](../../.github/workflows/pr-validation.yml).
- The requested component when the release workflow calls component CI.

## Web dependency evidence (DEP-M02)

For a web release, open the Actions run for its release tag and select **Verify and scan the selected component → Frontend / web**. In the run summary download `sbom-web-<revision>-<run ID>-<attempt>` within seven days. For a PR use its Component CI run and tested merge SHA. Retain the artifact with release evidence before it expires. On a partial rerun use the attempt that built the web image.

- `web.cdx.json` is a CycloneDX 1.5 inventory of unique locked npm packages. Required entries cover production dependencies. Optional entries are development-only tools such as Vite, TypeScript and Vitest. Platform-specific packages are included even when the runner skips installation. This is a pre-build inventory, not a list of files shipped in nginx. The separate image scan covers the container.
- `build.json` records the Git revision, run, attempt, lockfile SHA-256 and SHA-256 of the compressed `image-web` archive. Compare the latter with `web.sha256` in the same run. The archive checksum differs from a published registry digest.
- Every selected web image must pass the existing smoke test and inventory verification. The verifier checks the expected CycloneDX fields, locked versions and integrity, direct dependencies and graph references. It rejects credential indicators and publishes only selected fields. The raw npm output stays on the runner. Unrelated service changes skip web generation. Run `node --test scripts/ci/web-sbom.test.mjs` to exercise the rejection and routing cases.

## Component checks

[Component CI](../../.github/workflows/ci.yml) runs when a pull request to main or develop opens, reopens or receives new commits. It compares the target branch SHA with the PR test merge commit. The planner tests and the **CI required** check run on every supported PR.

| Changed input | Automated PR checks |
|---|---|
| Web source or frontend tooling | Web lint, tests, type checking, bundle and image scan |
| Web manifests and lockfiles | Web checks plus dependency audit |
| One Java module, including an adapter | Verify that module, generate its SBOM and scan its image |
| Shared Maven build | Verify all Java modules |
| Container base or nginx config | Rebuild and scan affected images |
| Local Compose, data fixtures or performance scripts | Planner tests and the required status |
| Shared contract or CI machinery | Verify all affected consumers |
| Documentation only | Planner tests and the required status |
| Missing comparison base | Run all component checks |

The required check accepts a skip only when the planner deliberately omitted that job. JaCoCo and Vitest require 90% overall line coverage per verified Java module or web app, and the changed-line gate requires 90% on executable lines touched by the PR. Image archives carry SHA-256 checksums and each Java component has a dependency SBOM. CI checks for credentials before uploading the image archives and fails for fixable critical vulnerabilities in selected images.

Reviews verification provisions a digest-pinned PostgreSQL 17 service on the disposable hosted runner. It uses a dedicated `review_test` database/role, a run-scoped synthetic password and a random loopback port. Only the Reviews verification step receives `REVIEW_TEST_JDBC_*`; other Java modules and package-only jobs do not start this service. The fixture applies the real Reviews migrations to random schemas, exercises independent transactions and removes those schemas. Check the JUnit report for `PostgresReviewPersistenceTest` with zero skips. A local run without the test database is not equivalent and cannot establish the adapter coverage gate. No deployed database, runtime credentials or persistent service volume is used.

## Instruction and project checks

[Documentation CI](../../.github/workflows/documentation.yml) checks the nested context links, contributor workflow and offline Project fixtures. The live [Project check](../../docs/Repository-Standards.md#verify-the-tracking-records) requires a person with read access. It has no deployment or write access requirement. The tests check the presence of review prompts. Humans check the actual evidence and the current head.

## Pull requests and releases

Use short-lived branches and small PRs into protected main. Use develop as a PR target only if the team already needs a shared integration branch. Direct branch pushes have no separate CI trigger. A push to a branch with an open PR refreshes the PR checks. Retargeting a stacked PR to `main` does not by itself start the default PR workflow. Update the branch from `main` or push the next change, then confirm the exact revision has a run.

After **CI required** passes, go to Actions → **Customer Portal PR validation** → **Run workflow**. Select the default branch, enter the open PR number and choose **e2e**. The run matches the current test merge commit to successful component CI evidence, reuses the selected scanned image archives and builds any other images with unit tests disabled. The hosted bootstrap and manual validation jobs share [the Docker preflight](prepare-docker.sh), which checks the active daemon API (1.49+) and Compose (2.36+) before starting containers. The temporary environment runs the same Nginx HTTPS template and web proxy as deployment. It verifies certificate trust, frontend responses and a gateway request to Commerce through the HTTPS endpoint. The Commerce probe is mounted only on the disposable PR stack. The suite also checks Eureka registration and data boundaries. A changed PR revision needs fresh CI and E2E evidence. If an artifact expired, rerun component CI.

The active default-branch ruleset requires one PR approval and **CI required**. It does not require branches to be up to date or make **Cross-service E2E** mandatory for all PRs. Use manual E2E for changes that need cross-service evidence; a result is valid only for the tested revision. After starting or rerunning a check, follow the exact run to a terminal result and verify it still applies to the current PR.

The **stress** option is available from the same manual workflow. It runs the bounded k6 profile and uploads its results. Its result has no merge requirement.

The [independent release workflow](../release/CONTEXT.md) runs when a stable GitHub Release is published for a component tag on main. It runs the same checks for that component, publishes the scanned image and attests its digest. The private guest checks the exact approved commit against its deployment record.

## Outputs

Component checks attach test, coverage, dependency and image evidence to the PR run. Manual E2E sets a merge status on the exact tested revision. Manual stress attaches a k6 summary to its run.

## Check

Use a single-service PR to confirm that only its component jobs run. After manual E2E succeeds, check that a new PR revision is not reported as tested by the earlier result. Run stress separately and verify that it does not affect merge eligibility.

## Maven dependency caching

Java jobs hash their Maven build inputs. On a miss they can reuse dependencies from an earlier run of the same component or the seed populated on protected main. Only the seed workflow writes the shared main seed, after dependency-definition or seed-recipe changes, or a manual run on main. On a new seed key it resolves build dependencies, runs Spotless to populate its dynamically resolved formatter, and proves it can repeat that formatting check offline before saving. GitHub scopes PR cache writes to the PR merge ref; do not run unreviewed PR code in a privileged main-branch cache job. Only the Maven repository is cached, not `target/`, credentials, test results, or release images. The seed is best effort: Maven still resolves required versions normally and any missing artifact still needs Central.

For a failed run, open the CI summary to see what ran, what was not selected, and which revision was tested. If Central returns HTTP 429 after Maven's own backoff, rerun failed jobs once rather than restarting all successful builds. For the cache rollout, compare cold, fallback and exact restores across two runs and one new PR after the main seed is available. Do not infer runner-minute savings from elapsed time alone.

For PRs, the first lookup is the exact component cache for the current Maven inputs and resolved Java version. On a miss, CI checks the matching protected-main seed in a separate lookup, preferring the formatter-ready recipe when available and then allowing the same-input legacy seed during rollout. Only after those lookups miss can an older verified cache for the same component and Java version be used. This ordering avoids a stale PR-branch cache shadowing the current main seed. The job summary identifies the matched key and tier; the legacy seed does not prove the formatter was prewarmed. Only PR jobs that pass Spotless, Maven verification and changed-line coverage save a verified component cache. Image-only jobs can read these caches but cannot save them. Release jobs retain their existing cache behavior.
