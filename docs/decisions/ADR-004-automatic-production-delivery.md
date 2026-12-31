# ADR-004: Deploy a release to Production after one approval in GitHub

- **Status:** accepted on 29 December 2026, but still switched off in code. A separate reviewed change switches it on after both signed-in checks below have passed on Production. After that, the timer stays off until one real rollback is verified. The [bootstrap guide](../../scripts/release/PRODUCTION-BOOTSTRAP.md) stays the rule for a manual rollout.
- **Date:** 2026-12-24
- **Deciders:** @Vinhle1710 proposed it. [@ncpz](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8101670957), [@mpe1903](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8187622725) and [@s4045608](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8189751359) agreed.
- **Tracking issue:** https://github.com/ISYS3462-Squad10HN/customer/issues/207

## Context

The owner of CI/CD wants releases to reach Production without manual work on the servers. Today an operator writes an approval file for each rollout. That file names one exact image, its evidence, a compatibility statement, a smoke check and an expiry time. DEP-M02 and DEP-U01 to U05 need a repeatable deployment, but they do not say who approves one.

The [review of #378](https://github.com/ISYS3462-Squad10HN/customer/pull/378) asked for a decision about who may publish, which releases may roll out together, how an approval is recorded and how to stop in an emergency.

The change recording this decision also updates the comment on the disabled approval job, the refusal messages in the controller and server command, the name of the server guard, and the corresponding tests. The job still has an unconditional false condition. Both commands still refuse every run. Enabling any of them requires a separate reviewed change.

## Options considered

1. **Keep one approval file per rollout.** A person looks at every rollout. It is a manual step for each of nine services, and it repeats facts that a machine can check.
2. **Approve in GitHub per release (chosen)**, with a protected environment. A person approves one exact release with one click, and everything after that is automatic. GitHub records who published and who approved.
3. **Treat the published release as the approval.** Nothing waits for a person. Publishing and approving are then the same step, so one mistake reaches Production.

## Decision

Option 2, under these rules. The first draft proposed option 3. The [independent review](https://github.com/ISYS3462-Squad10HN/customer/pull/378#pullrequestreview-6491114462) recommended option 2, and the owner agreed on 24 December 2026.

| Question | Rule |
|---|---|
| Who may approve | A required reviewer of the `production` environment. These are @ncpz, @mpe1903, @khoile4058565 and @s4045608. Nobody may approve a release that they drafted or published, or whose latest build they started, so each release needs two people. The owner agreed to this on 26 December 2026. The environment has to forbid self-review and an administrator bypass, or the workflow does not sign. |
| What is approved | One service, one version, one commit, one registry digest, its compatibility line and the exact attempt of its build. `production-approval.yml` on `main` shows all of it before anyone approves, signs it after the approval, and refuses if any of it changed in between. Each server checks that signature. An approval counts for one day, only in the first attempt of the run that asked for it, and never for another version. |
| Which image | `release.yml` builds a new image from the tagged commit, which must be on `main`, after that service's CI and image scan pass. The owner chose this on 26 December 2026 instead of releasing the exact image that Testing ran. |
| Releases that depend on each other | The release notes must contain `Compatibility: rolling-compatible`, which states that the version works with the running versions of the other services. Without that line, or with `coordinated`, people roll it out by hand in a reviewed order. A newer release cannot skip over it. |
| Working service | The reviewed smoke script of that server must pass before the replacement, after it and after a rollback. Each time, a test account signs in, reads its own profile and signs out. The script also checks without an account that the approved image keeps running, that the service and its data stores are healthy, and that web reaches the gateway. That part is supplementary and never enough on its own. [@ncpz](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8208803532) decided this on 30 December 2026, and [@s4045608](https://github.com/ISYS3462-Squad10HN/customer/pull/448#pullrequestreview-6555469073) added the check after a rollback. It replaces the temporary check without an account that [@mpe1903](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8187622725) and [@s4045608](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8189751359) had agreed to on 29 December.<br><br>The same journey also has to pass [through the portal's public address](https://github.com/ISYS3462-Squad10HN/customer/pull/448#issuecomment-8211895986), as a customer makes it. Both journeys must pass before and after deployment and after rollback. A failed public journey stops further releases pending an operator decision. In [the confirmed #207 decision](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8216236426), Vinh owns implementation, Hùng and Phong review their respective scopes, and Nam accepts actual Production evidence. |
| Failure | Either authenticated pre-check failing prevents deployment. A failed local post-check triggers automatic restoration of the previous verified digest. A failed customer-facing post-check stops all further releases, alerts the operator and requires an explicit rollback decision; it does not itself trigger automatic rollback. After any rollback, both checks must pass to verify recovery. If recovery cannot be verified, nothing deploys anywhere. While the two servers of a service run different versions, no other service deploys. |
| Audit | GitHub records who published and who approved, and when. The signed approval names the approver, the publishers and both runs. The controller's journal records each attempt and its result. Each server keeps the deployed record and the attestation. |
| Emergency stop | Stop the timer and the service on the controller. To block a server itself, write the reason to `/var/lib/roomscanner-production/halted` there. It then refuses every release, also an approved one. A server still finishes, or rolls back, the one service that it is replacing. The others are not affected. |
| Operator | @Vinhle1710. The operator receives the alerts and is the person who clears a stop. |

## Consequences

- An approved release reaches Production within minutes. Local post-check failure triggers automatic rollback; a customer-facing failure halts delivery for an operator decision.
- Every release waits for one click. A newer release that waits also holds back an older one that was approved, because only the newest version is considered.
- A signed approval cannot be withdrawn. Rejecting a later attempt or deleting the release stops the controller, but someone who controls the controller could still use the approval for one day on a server with an older version. The `halted` file on the server prevents that.
- The approval depends on the settings of the environment. A repository administrator can change them, and GitHub records that. The workflow refuses to sign when the environment has no named reviewers, allows self-review or lets administrators bypass it.
- Production image transfer must respect the agreed private artifact boundary. Only authorized recipients may retrieve the approved image and its evidence; broader artifact visibility is not authorized. The disabled implementation does not yet establish that boundary. A separately reviewed change must demonstrate private transfer before activation, or obtain explicit team agreement to a different boundary. An image scan does not substitute for access control.
- The compatibility line is a promise by the publisher. It must not override a required paired image/configuration migration, as demonstrated by [#389](https://github.com/ISYS3462-Squad10HN/customer/pull/389). The smoke check may show that it is wrong, but does not prove that it is right.
- The controller holds a GitHub read token and the keys to the servers. Each server still checks the attestation and the approval itself, so the controller alone cannot deploy another image.
- The released image is not guaranteed to be identical to the one on Testing. It is a new build, so a base image or a download may have changed in between. Nothing checks that Testing ran the commit either, so the approver has to look at that. The smoke check on the server and the rollback limit the damage, but they do not replace that test.
- The signed-in read uses Identity, the gateway and web. The smoke check does not notice a broken feature in another service that still reports healthy. Such a release stays until a person sees the problem and publishes a fix.
- Every deployment now depends on sign-in. While customers cannot sign in, every release is refused. If sign-in breaks during a deployment, for whatever reason, the rollback cannot be verified either, and everything stops until a person clears it.
- Automatic delivery cannot install the first version with sign-in, because the running version has to pass the same check. The [agreed one-time bootstrap](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8244283518) requires its own authorization, the documented prerequisites and recovery procedure, a coherent approved digest set and reviewed account-free checks while a test account cannot yet exist. If a check fails, halt. Once sign-in and activation work, both authenticated checks must pass. That manual rollout does not count as acceptance of automatic delivery.
- Database migrations are not rolled back.

These conditions cannot be waived:

- The code stays switched off until sign-in works on Production, both signed-in checks have passed there, and @ncpz and @s4045608 have confirmed that on [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207).
- Nothing deploys automatically to a server until a reviewed smoke script and its test account are installed there. The separate one-time manual bootstrap exception above does not waive the automatic gate.
- The private artifact boundary must be demonstrated before activation; no broader visibility is authorized without explicit team agreement.
- The timer stays off until one real rollback is verified. A person starts the controller by hand for that rehearsal, for one service only, so the code has to be switched on first.

## Affected requirements / contract entries

Supports DEP-M02 and DEP-U01 to U05 through [#75](https://github.com/ISYS3462-Squad10HN/customer/issues/75) and [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207). No CP–PP or PMS contract entry changes. [ADR-003](ADR-003-canary-pre-releases.md) stays: a pre-release never deploys. This record makes one change there: a stable release builds a new image, and only a canary promotion would need the exact image that Testing accepted. The behaviour is described in the [production delivery guide](../../infra/production-cd/README.md).
