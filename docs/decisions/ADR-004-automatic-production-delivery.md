# ADR-004: Deploy a release to Production after one approval in GitHub

- **Status:** proposed. Until the team accepts it, the approval rule in [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207) and the [bootstrap guide](../../scripts/release/PRODUCTION-BOOTSTRAP.md) stays in force and the timer stays off.
- **Date:** 2026-12-24
- **Deciders:** @Vinhle1710 proposes it. The team has to agree, with @ncpz as independent reviewer.
- **Tracking issue:** https://github.com/ISYS3462-Squad10HN/customer/issues/207

## Context

The owner of CI/CD wants releases to reach Production without manual work on the servers. Today an operator writes an approval file for each rollout. That file names one exact image, its evidence, a compatibility statement, a smoke check and an expiry time. DEP-M02 and DEP-U01 to U05 need a repeatable deployment, but they do not say who approves one.

The [review of #378](https://github.com/ISYS3462-Squad10HN/customer/pull/378) asked for a decision about who may publish, which releases may roll out together, how an approval is recorded and how to stop in an emergency.

## Options considered

1. **Keep one approval file per rollout.** A person looks at every rollout. It is a manual step for each of nine services, and it repeats facts that a machine can check.
2. **Approve in GitHub per release (proposed)**, with a protected environment. A person approves one exact release with one click, and everything after that is automatic. GitHub records who published and who approved.
3. **Treat the published release as the approval.** Nothing waits for a person. Publishing and approving are then the same step, so one mistake reaches Production.

## Decision

Proposed: option 2, under these rules. The first draft proposed option 3. The [independent review](https://github.com/ISYS3462-Squad10HN/customer/pull/378#pullrequestreview-6491114462) recommended option 2, and the owner agreed on 24 December 2026. The team has not accepted it yet. Until then the approval workflow does not start, and the controller and the server command refuse every run. All three are switched off in code.

| Question | Rule |
|---|---|
| Who may approve | A required reviewer of the `production` environment. @Vinhle1710 and @ncpz are proposed. Nobody may approve a release that they drafted or published, or whose latest build they started, so each release needs two people. The environment has to forbid self-review and an administrator bypass, or the workflow does not sign. |
| What is approved | One service, one version, one commit, one registry digest, its compatibility line and the exact attempt of its build. `production-approval.yml` on `main` shows all of it before anyone approves, signs it after the approval, and refuses if any of it changed in between. Each server checks that signature. An approval counts for one day, only in the first attempt of the run that asked for it, and never for another version. |
| Tested image | Testing must have accepted the same digest, in a file signed with its own key and valid for at most 14 days. A rebuilt image or a fixture build has no such file. |
| Releases that depend on each other | The release notes must contain `Compatibility: rolling-compatible`, which states that the version works with the running versions of the other services. Without that line, or with `coordinated`, people roll it out by hand in a reviewed order. A newer release cannot skip over it. |
| Working service | The reviewed smoke script of that server must pass before the replacement, after it and after a rollback. |
| Failure | The server restores the previous digest. If it cannot verify that, nothing deploys anywhere. While the two servers of a service run different versions, no other service deploys. |
| Audit | GitHub records who published and who approved, and when. The signed approval names the approver, the publishers and both runs. The controller's journal records each attempt and its result. Each server keeps the deployed record and the attestation. |
| Emergency stop | Stop the timer and the service on the controller. To block a server itself, write the reason to `/var/lib/roomscanner-production/halted` there. It then refuses every release, also an approved one. A server still finishes, or rolls back, the one service that it is replacing. The others are not affected. |
| Operator | @Vinhle1710 is proposed. The operator receives the alerts and is the person who clears a stop. |

## Consequences

- An approved release reaches Production within minutes, and a broken one is rolled back without a person.
- Every release waits for one click. A newer release that waits also holds back an older one that was approved, because only the newest version is considered.
- A signed approval cannot be withdrawn. Rejecting a later attempt or deleting the release stops the controller, but someone who controls the controller could still use the approval for one day on a server with an older version. The `halted` file on the server prevents that.
- The approval depends on the settings of the environment. A repository administrator can change them, and GitHub records that. The workflow refuses to sign when the environment has no named reviewers, allows self-review or lets administrators bypass it.
- The approved image can be downloaded for one day by anyone with a GitHub account. The owner still has to decide whether that is acceptable. The alternative is a private transfer to the controller.
- The compatibility line is a promise by the publisher. It must not override a required paired image/configuration migration, as demonstrated by [#389](https://github.com/ISYS3462-Squad10HN/customer/pull/389). The smoke check may show that it is wrong, but does not prove that it is right.
- The controller holds a GitHub read token and the keys to the servers. Each server still checks the attestation, the approval and the acceptance itself, so the controller alone cannot deploy another image.
- Nothing deploys until [#300](https://github.com/ISYS3462-Squad10HN/customer/issues/300) publishes the image that Testing accepted and signs the acceptance. Discovery also needs Testing to run its normal image.
- Database migrations are not rolled back.

These conditions cannot be waived. The code stays switched off until all of them are met:

- The team accepts this record.
- Testing's acceptance is bound to the run on `main` that built the image, and a server refuses a well-formed acceptance that names another run or attempt. Today a server checks only the format of the run and of the Testing revision. One test has to pass a record from the real producer ([#392](https://github.com/ISYS3462-Squad10HN/customer/pull/392)) to the server.
- That acceptance comes only from Testing's normal setup, without fixtures and after its smoke check.
- A reviewed smoke script is installed on each server.
- One real rollback is verified.

## Affected requirements / contract entries

Supports DEP-M02 and DEP-U01 to U05 through [#75](https://github.com/ISYS3462-Squad10HN/customer/issues/75), [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207) and [#300](https://github.com/ISYS3462-Squad10HN/customer/issues/300). No CP–PP or PMS contract entry changes. [ADR-003](ADR-003-canary-pre-releases.md) stays: a pre-release never deploys. The behaviour is described in the [production delivery guide](../../infra/production-cd/README.md).
