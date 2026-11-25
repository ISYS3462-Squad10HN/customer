# CI routing and image ownership

## Inputs

- [Workflow](../../.github/workflows/ci.yml), [planner](plan.mjs), [routing tests](plan.test.mjs), [Maven reactor](../../pom.xml), and [web package](../../apps/web/package.json).
- Working input is the tree under test and its base SHA. A pull request uses the base SHA and checked-out merge tree. A push uses the previous SHA. A merge queue uses its base SHA and queue tree.

## Process

| Changed input | Selected work |
|---|---|
| Web source or frontend tooling | Web lint, tests, type checking, production bundle and one web image |
| Web manifests and lockfiles | Web checks and dependency advisory check |
| One Java module | Verify and package that module, produce its SBOM and build that image |
| Gateway, registry or cross-service adapter | Verify the changed unit and run isolated stack smoke |
| Shared Maven build | Verify Java modules and smoke the stack |
| Container base or nginx config | Rebuild the affected images, with app unit tests skipped for runtime-only edits |
| Compose or smoke configuration | Run stack smoke without selecting deployable image artifacts |
| Shared contract or workflow | Verify all consumers conservatively and run stack smoke |
| Documentation only | Run planner tests and the required gate |
| Scheduled check | Audit the frontend lockfile. Dependabot proposes dependency upgrades independently. |
| Missing or invalid comparison base | Run the full plan |

Keep the required workflow active for all PRs. **CI required** accepts a skip only when the planner deliberately omitted that job. Update the planner and its tests when adding a runtime module or shared input. Git diffs handle both sides of renames and files with spaces.

## Outputs

An image artifact named image-UNIT for each selected deployable, with the tested Git revision attached to the image. Java jobs also upload their own JUnit, JaCoCo and dependency SBOM evidence. Cross-service smoke reuses available images and packages any missing units locally with Maven tests disabled. Those helper images are outside the release artifacts.

## Check

Run node --test scripts/ci/plan.test.mjs and inspect the CI check. Confirm that an isolated change creates only the intended image artifacts and permits skips for all other jobs.
