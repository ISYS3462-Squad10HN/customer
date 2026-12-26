# ADR-003: Defer canary pre-releases

- **Status:** accepted
- **Date:** 2026-12-23
- **Deciders:** @Vinhle1710, with @ncpz as independent reviewer
- **Tracking issue:** https://github.com/ISYS3462-Squad10HN/customer/issues/344

## Context

A canary would let one guest run a component image before the team calls that version stable. GitHub has a pre-release flag for this, but the release path accepts stable releases only. [DEP-M02](../design/Requirements-Coverage.md) asks the team to Dockerize every service, data store and the frontend. It does not ask for a canary stage. The question came from the [CI/CD decisions on #320](https://github.com/ISYS3462-Squad10HN/customer/pull/320#issuecomment-7961436472).

Four places decide what happens to a pre-release today:

| Step | Current handling | Effect |
|---|---|---|
| [`release.yml`](../../.github/workflows/release.yml) | It starts on `published`, and its first job requires `prerelease == false`. Every other job needs that one. | All jobs skip. There is no build, scan, image or attestation. |
| [`release-page.yml`](../../.github/workflows/release-page.yml) | It documents successful release runs and needs their `release-COMPONENT` artifact. | A manual run for a pre-release stops at the tag check, or at the artifact download when its tag looks stable. The page is not edited. |
| [`verify-bootstrap-set.py`](../../scripts/release/verify-bootstrap-set.py) | `verify_tag` refuses a draft or pre-release. `latest_release_tags` ignores both. The version must be `vX.Y.Z`. | A pre-release cannot be verified or selected, even if someone supplies its run ID. |
| [`production-candidate.yml`](../../.github/workflows/production-candidate.yml) | It verifies the run that just succeeded, or the latest stable release of each component. | A pre-release never becomes a candidate. |

[`plan.mjs`](../../scripts/release/plan.mjs) and [`deploy.sh`](../../scripts/release/deploy.sh) also refuse a tag such as `web/v0.1.0-rc.1`. The guest checks the approved commit, tag and attestation again before it changes a container.

## Options considered

1. **Keep stable releases only (chosen).** One path stays tested and every refusal above stays simple. A problem found after publishing needs a new patch version, and the guest falls back to its last healthy digest.
2. **Publish pre-releases through the same workflow.** Removing the one condition in `release.yml` looks small, but the image would share the stable registry path and signer. The verifier would then be the only thing that separates a canary from a production candidate.
3. **Add a separate canary channel.** This gives a clear boundary. It also needs changes in every step listed below, a guest to run it on and someone to watch it. The guests for #75 and #207 are not running this release path yet.

## Decision

Defer canary pre-releases, as [confirmed in #344](https://github.com/ISYS3462-Squad10HN/customer/issues/344#issuecomment-7991490222). Stable publishing and Production candidate selection stay unchanged: a stable release builds a new image from its tagged commit. This decision authorizes no canary implementation or deployment.

Look at this again when the stable rollout and its rollback have run on the target guests under [#75](https://github.com/ISYS3462-Squad10HN/customer/issues/75) and [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207), [#300](https://github.com/ISYS3462-Squad10HN/customer/issues/300) can promote the exact immutable image digest named by a signed, unexpired Testing acceptance without rebuilding it, and a release owner can name what a canary would catch that CI and the readiness check do not. Open a separate implementation task at that point.

### What an approved canary would have to change together

- **Tag.** Use `COMPONENT/vX.Y.Z-rc.N` and extend the parser and its order, so that `v0.1.0-rc.1` sorts before `v0.1.0`. Leave the stable `VERSION` rule in the verifier alone.
- **Publishing.** Run the same component gates. Push to a separate package or a clearly marked tag, and never move a stable tag.
- **Scan and attestation.** Keep the same scan rule and the same digest attestation. A canary gets no exception.
- **Verification.** Give canaries their own policy with its own result. The production check must keep `prerelease is False`.
- **Deployment.** Accept a canary only on a guest that is marked for it, with the same commit, tag and attestation checks. Add a check of the pre-release flag on production guests.
- **Promotion.** Put the stable tag on the same immutable digest that Testing accepted, under [#300](https://github.com/ISYS3462-Squad10HN/customer/issues/300). Require a signed, unexpired Testing acceptance that names that digest. Testing does not sign an acceptance or record a registry digest today, so #300 must add both. Refuse a different digest even when it comes from the same commit. A rebuilt image is a new candidate and must pass Testing again. Refuse fixture builds. Testing runs Discovery with [synthetic search data](../../.github/workflows/main-validation.yml), so that image can never be promoted, and Discovery needs its real image accepted in Testing first. `release.yml` rebuilds the image today, so this depends on #300. Do not clear the pre-release flag to promote. `release.yml` listens for `published`, and this team has not tested whether that edit starts it.

### Scenarios

| Scenario | Today | Required if canaries are approved |
|---|---|---|
| Stable release, all gates pass | The image is published and attested. The run is verified as a candidate and applying it stays a separate approval. | The accepted digest is promoted under #300. The other gates stay. [ADR-004](ADR-004-automatic-production-delivery.md) proposes instead that stable releases keep building a new image. The team has not accepted that yet. |
| Pre-release | Every release job skips. No image exists and nothing is selected. | The image goes to the canary channel only. Production selection still ignores it. |
| Failed scan (critical finding with a fix) | The build job fails, so publishing does not run. There is no artifact to verify. | The same for a canary |
| Missing or wrong attestation | The candidate check and the guest check both refuse the image. | The same for a canary |
| Promotion with the digest Testing accepted | Not available. A stable release builds a new image. | The stable tag points to that digest, with its signed Testing acceptance recorded |
| Promotion with a different digest from the same commit, or without signed Testing acceptance | Not checked. The release path does not read Testing acceptance. | Refused. The other digest is a new candidate for Testing |

These negative cases must stay refused in any later change. [ADR-004](ADR-004-automatic-production-delivery.md) proposes that the two digest cases at the end apply only to promoting a canary, because a stable release builds a new image. The team has not accepted that yet. The refusal of images with test data applies to every production candidate, stable or canary.

- A pre-release run ID passed to the production verifier.
- A stable-looking tag whose release has the pre-release flag. The verifier refuses it and [`test_prerelease_is_not_stable`](../../scripts/release/test-verify-bootstrap-set.py) covers that. The guest script does not read the flag. It relies on the approved commit, tag and attestation.
- A pre-release with a higher number than the latest stable release. The selection tests in the same file cover this today.
- A canary digest given to a production guest with a stable tag name.
- A canary that passed its scan but was never approved.
- An image built from a test fixture, even if Testing accepted it. The release build refuses to make one, and the ADR-004 server script refuses one before Docker imports it ([`test_image_with_test_data_or_another_source_never_reaches_docker`](../../scripts/deploy/production/test_apply.py)).
- A rebuilt image from the commit that Testing accepted, because its digest is different.
- A digest with no signed Testing acceptance, or with an acceptance that has expired or names another digest.

## Consequences

The team keeps one release path and cannot try an image on a guest under a pre-release label. Checks before a stable release stay with component CI, the manual end-to-end run and staging. Marking a release as a pre-release by mistake is safe but publishes nothing, so the owner has to release a new stable version.

## Affected requirements / contract entries

Supports DEP-M02 through [#205](https://github.com/ISYS3462-Squad10HN/customer/issues/205) and [#319](https://github.com/ISYS3462-Squad10HN/customer/issues/319). No CP–PP or PMS contract entry changes. The [release runbook](../../scripts/release/CONTEXT.md) already says that a pre-release builds no image.
