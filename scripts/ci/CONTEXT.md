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
| Documentation only (including the generated root `CHANGELOG.md`) | Planner tests and the required status |
| Missing comparison base | Run all component checks |

On protected main, a push limited to `CHANGELOG.md` and Markdown in the known
`docs/`, `architecture/` and `verification/` trees produces no component image
build or Testing source proof. Mixed runtime changes and missing comparison
history retain the normal scoped/full validation path; manual rehearsals remain
full. A skipped changelog refresh cannot become the base of a later runtime
push: Testing selection still uses the last suitable verified green ancestor.

The required check accepts a skip only when the planner deliberately omitted that job. JaCoCo and Vitest require 90% overall line coverage per verified Java module or web app, and the changed-line gate requires 90% on executable lines touched by the PR. Image archives carry SHA-256 checksums and each Java component has a dependency SBOM. CI checks for credentials before uploading the image archives and fails for fixable critical vulnerabilities in selected images.

Reviews verification provisions a digest-pinned PostgreSQL 17 service on the disposable hosted runner. It uses a dedicated `review_test` database/role, a run-scoped synthetic password and a random loopback port. Only the Reviews verification step receives `REVIEW_TEST_JDBC_*`; other Java modules and package-only jobs do not start this service. The fixture applies the real Reviews migrations to random schemas, exercises independent transactions and removes those schemas. Check the JUnit report for `PostgresReviewPersistenceTest` with zero skips. A local run without the test database is not equivalent and cannot establish the adapter coverage gate. No deployed database, runtime credentials or persistent service volume is used.

## Nginx behaviour

[`nginx-auth-replay.test.mjs`](nginx-auth-replay.test.mjs) runs with the planner tests on every PR. It starts two stand-in gateways, two web proxies and one ingress in Docker for `testing.conf` and for `https.conf.template`. The gateways hang up without an answer. A Google callback must reach them once, while an ordinary read must reach them more than once. It also checks which visitor address arrives. For the template it uses the networks of the production web VM: a request from the tunnel is counted for the visitor, and a forged address changes nothing for the published HTTPS port, another container next to web, or another container next to the tunnel. Outside CI only the text checks run. Set `CI=1` to run all of it on a computer with Docker and OpenSSL.

[`nginx-picture.test.mjs`](nginx-picture.test.mjs) puts each of the three proxies in front of two servers that hang up. The upload of a profile picture must reach them once, and no log of the proxy may contain the link of a picture. `CI=1` runs all of it here too.

## Identity failover script

[`identity-failover.test.mjs`](identity-failover.test.mjs) checks with a stand-in for Docker that the [local failover check](../../verification/95-identity-failover.md) touches only the stack it created. CI does not run the outages themselves.

## Container base images

Every external `FROM` in `infra/docker/*Dockerfile` names a readable tag and the digest of its multi-platform index, as `image:tag@sha256:...`. Docker uses the digest, so a rebuild starts from the reviewed base even if the tag moves. [`base-images.test.mjs`](base-images.test.mjs) runs with the planner tests on every PR. It fails when an external base has no tag or digest, or when two Dockerfiles pin different digests for one tag. It does not read `COPY --from` or Compose files.

| Base | Pinned index digest, 23 December 2026 |
|---|---|
| `maven:3.10.2-eclipse-temurin-25` | `sha256:25a72c8162e96dc6ed3a4e73abc5487bdf23860a57a0b5917f63ba6b8ff8eea2` |
| `eclipse-temurin:25-jre-jammy` | `sha256:61902da0fe68cdaaf5f17c467b2caefad3fe5c82c8de7bc5a994b6d3cb32c9d0` |
| `nginxinc/nginx-unprivileged:1.31-alpine` | `sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e` |
| `node:26.15.1-bookworm-slim` | `sha256:91800df00693b328158b9ed5ed77eb28d63afdba500fed37789eed57dc17e214` |

The previous Maven builder pin was maven:3.10.0-eclipse-temurin-25@sha256:84bd96155bf37d1be2858433aee89320f487c2d21faf06406640e7dc2b82d686. It is the Maven rollback point. Both Maven 3.10.2 builders retain Java 25; a JDK-major change requires a separate toolchain decision.

At the original 3.10.0 pin, Trivy 0.76.2 found no high or critical vulnerability with a fix in five images built from the original pins: the web and service registry images from both the CI and local files, and the Discovery fixture. The web images were built without a cache.

To update a base:

1. Read the current digest with `docker buildx imagetools inspect IMAGE:TAG --format '{{.Manifest.Digest}}'`. Check that the index still lists `linux/amd64` and `linux/arm64`.
2. Replace the digest in every Dockerfile that uses the tag and in the table above, in one PR. The weekly Dependabot check covers `/infra/docker`. Review a PR from it the same way and update the table on its branch.
3. Run `node --test scripts/ci/base-images.test.mjs`. Component CI rebuilds and scans the images that use the `eclipse-temurin` and `nginx-unprivileged` bases. The `maven` and `node` bases are only in the local and fixture files. [Local Docker smoke](../../.github/workflows/local-docker-smoke.yml) builds the `*.local.Dockerfile` files when they change, without a scan. No PR check builds the fixture file, so run `docker build -f infra/docker/discovery.fixture.Dockerfile --target testing .` before merging a new `maven` or `eclipse-temurin` digest.

To revert, restore the previous digest from the Git history of this table in a new PR and repeat steps 2 and 3. A revert can bring back a fixed vulnerability, so scan the image before merging. A running guest keeps its published image digest and is not affected by either change.

A pinned base does not make the whole image reproducible. The web images still run `apk upgrade` during the build. A local Docker cache can keep an old result of that step for as long as the digest stays the same, so build the web image with `--no-cache` before a local scan. Hosted runners start without that cache.

## Testing fixtures

Main validation passes `testing_discovery_fixture: true`, so Discovery and Web build their Testing images. The Discovery fixture refuses any other branch and any release. [`check-fixture-boundary.sh`](check-fixture-boundary.sh) rejects the fixture label, classes or data from normal service and web images before upload. Releases use the same jobs without the flag. Pull-request CI also builds a distinct, labelled Testing Web image and checks its exact revision and both PP and PMS catalogue markers with [`check-testing-web-image.sh`](check-testing-web-image.sh); it does not export or publish that separate PR image. The registered PP city directory includes Amakusa and Sapporo even in normal builds; the fixture checks distinguish the CP-only Amakusa region metadata (literal or JS-escaped tabs) and still reject fixture resource/class paths and shared markers. The actual pinned PP directory has a distinct resource name and must not be confused with synthetic stock. These checks establish fixture packaging, not signed Testing or live partner acceptance.

## Public room-media build inputs (#89)

The normal web bundle takes two optional public settings: `VITE_LOCAL_ROOM_MEDIA_SCOPE`
(one `{origin,pathPrefix}` object) and `VITE_PMS_ROOM_MEDIA_ORIGINS` (owner-keyed
objects of that shape). Keep the four repository variables unset until the owner
confirms the actual public HTTPS origin, directory prefix and redirect policy:

| Environment | Local scope variable | Shared scopes variable |
|---|---|---|
| Testing | `ROOMSCANNER_TESTING_LOCAL_ROOM_MEDIA_SCOPE` | `ROOMSCANNER_TESTING_PMS_ROOM_MEDIA_ORIGINS` |
| Production | `ROOMSCANNER_PRODUCTION_LOCAL_ROOM_MEDIA_SCOPE` | `ROOMSCANNER_PRODUCTION_PMS_ROOM_MEDIA_ORIGINS` |

Only the protected main Testing build receives Testing variables, and only the stable
release build receives Production variables. Ineligible workflows receive empty values;
missing settings never fall back to the other environment. The selector rejects
malformed configuration and sends the selected public strings only to the web
bundle step. Do not put secrets, private addresses, or signed URLs in these public
settings. Record owner confirmation, the exact configured scope, tagged/reviewed
source and built digest before any activation; a later variable change requires
a new reviewed build and acceptance. See [API #53](https://github.com/ISYS3462-Squad10HN/api-contract/pull/53)
and [Customer #485](https://github.com/ISYS3462-Squad10HN/customer/pull/485) for the separate reader and paired Testing evidence.
No actual origin is configured by this change. To revert to fallback, unset the
relevant variables and rebuild through the ordinary reviewed pipeline.

## Instruction and project checks

[Documentation CI](../../.github/workflows/documentation.yml) checks the nested context links, contributor workflow and offline Project fixtures. The live [Project check](../../docs/Repository-Standards.md#verify-the-tracking-records) requires a person with read access. It has no deployment or write access requirement. The tests check the presence of review prompts. Humans check the actual evidence and the current head.

## Pull requests and releases

Use short-lived branches and small PRs into protected main. Use develop as a PR target only if the team already needs a shared integration branch. Direct branch pushes have no separate CI trigger. A push to a branch with an open PR refreshes the PR checks. Retargeting a stacked PR to `main` does not by itself start the default PR workflow. Update the branch from `main` or push the next change, then confirm the exact revision has a run.

After **CI required** passes, go to Actions → **Customer Portal PR validation** → **Run workflow**. Select the default branch, enter the open PR number and choose **e2e**. The run matches the current test merge commit to successful component CI evidence, reuses the selected scanned image archives and builds any other images with unit tests disabled. The hosted bootstrap and manual validation jobs share [the Docker preflight](prepare-docker.sh), which checks the active daemon API (1.49+) and Compose (2.36+) before starting containers. The temporary environment runs the same Nginx HTTPS template and web proxy as deployment. It verifies certificate trust, frontend responses and a gateway request to Commerce through the HTTPS endpoint. The Commerce probe is mounted only on the disposable PR stack. The suite also checks Eureka registration and data boundaries. A changed PR revision needs fresh CI and E2E evidence. If an artifact expired, rerun component CI.

The active default-branch ruleset requires one PR approval and **CI required**. It does not require branches to be up to date or make **Cross-service E2E** mandatory for all PRs. Use manual E2E for changes that need cross-service evidence; a result is valid only for the tested revision. After starting or rerunning a check, follow the exact run to a terminal result and verify it still applies to the current PR.

The **stress** option is available from the same manual workflow. It runs the bounded k6 profile and uploads its results. Its result has no merge requirement.

The [independent release workflow](../release/CONTEXT.md) runs when a stable GitHub Release is published for a component tag on main. It runs the same checks for that component, publishes the scanned image and attests its digest. After it succeeds, a separate [release page workflow](../../.github/workflows/release-page.yml) records the image and the change list on the release page. The private guest checks the exact approved commit against its deployment record.

## Outputs

Component checks attach test, coverage, dependency and image evidence to the PR run. Manual E2E sets a merge status on the exact tested revision. Manual stress attaches a k6 summary to its run.

## Check

Use a single-service PR to confirm that only its component jobs run. After manual E2E succeeds, check that a new PR revision is not reported as tested by the earlier result. Run stress separately and verify that it does not affect merge eligibility.

## Maven dependency caching

PR Java jobs restore one shared Maven seed from protected main. If the PR changes a Maven input, they fall back to the newest older main seed and download what is missing. PR jobs never save a cache, because eight copies of about 500 MB per PR pushed the repository past GitHub's 10 GB limit. Main and release jobs keep a cache per component and can fall back to the same seed. Only the seed workflow writes the shared main seed, after dependency-definition or seed-recipe changes, or a manual run on main. On a new seed key it resolves build dependencies, runs Spotless to populate its dynamically resolved formatter, downloads the SBOM plugin, and runs the service registry tests because Surefire resolves its JUnit provider only when tests run. It repeats the formatting check and those tests offline before saving. Do not run unreviewed PR code in a privileged main-branch cache job. Only the Maven repository is cached, not `target/`, credentials, test results, or release images. The seed is best effort: Maven still resolves required versions normally and any missing artifact still needs Central.

For a failed run, open the CI summary to see what ran, what was not selected, and which revision was tested. If Central returns HTTP 429 after Maven's own backoff, rerun failed jobs once rather than restarting all successful builds. Do not infer runner-minute savings from elapsed time alone.

The PR job summary says whether the job used the current main seed, an older main seed or no cache, and names the matched key. GitHub removes a cache that nothing has read for seven days. If a summary says "Cold miss", run the **Warm Maven dependency cache** workflow on `main` to restore the seed.
