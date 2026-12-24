# ADR-004: Deploy published releases to Production automatically

- **Status:** proposed. Until the team accepts it, the approval rule in [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207) and the [bootstrap guide](../../scripts/release/PRODUCTION-BOOTSTRAP.md) stays in force and the timer stays off.
- **Date:** 2026-12-24
- **Deciders:** @Vinhle1710 proposes it. The team has to agree, with @ncpz as independent reviewer.
- **Tracking issue:** https://github.com/ISYS3462-Squad10HN/customer/issues/207

## Context

The owner of CI/CD wants a published release to reach Production without a manual step. Today an operator writes an approval file for each rollout. That file names one exact image, its evidence, a compatibility statement, a smoke check and an expiry time. DEP-M02 and DEP-U01 to U05 need a repeatable deployment, but they do not say who approves one.

The [review of #378](https://github.com/ISYS3462-Squad10HN/customer/pull/378) asked for a decision about who may publish, which releases may roll out together, how an approval is recorded and how to stop in an emergency.

## Options considered

1. **Keep one approval file per rollout.** A person looks at every rollout. It is a manual step for each of nine services, and it repeats facts that a machine can check.
2. **Approve in GitHub per release**, with a protected environment. This separates the person who publishes from the person who approves, and GitHub records both. Every release waits for a second person.
3. **Treat the published release as the approval, and check the rest automatically (proposed).** Nothing waits for a person, so the checks have to refuse what a person would have refused.

## Decision

Proposed by the owner: option 3, under these rules. [Independent review](https://github.com/ISYS3462-Squad10HN/customer/pull/378#pullrequestreview-6491114462) recommends option 2, with a protected exact-release approval followed by automatic execution. Neither option has been accepted; the existing manual approval remains authoritative. Both automatic entry points refuse execution pending a reviewed approval implementation.

| Question | Rule |
|---|---|
| Who may approve | Anyone who can publish a release in this repository. Its commit must already be on protected `main`, so another person has reviewed the code. The publisher may be the author of the change. |
| What is approved | One service, one version, one commit and one registry digest. |
| Tested image | Testing must have accepted the same digest, in a file signed with its own key and valid for at most 14 days. A rebuilt image or a fixture build has no such file. |
| Releases that depend on each other | The release notes must contain `Compatibility: rolling-compatible`, which states that the version works with the running versions of the other services. Without that line, or with `coordinated`, people roll it out by hand in a reviewed order. A newer release cannot skip over it. |
| Working service | The reviewed smoke script of that server must pass before the replacement, after it and after a rollback. |
| Failure | The server restores the previous digest. If it cannot verify that, nothing deploys anywhere. While the two servers of a service run different versions, no other service deploys. |
| Audit | GitHub records who published and when. The controller's journal records each attempt and its result. Each server keeps the deployed record and the attestation. |
| Emergency stop | Stop the timer and the service on the controller. A server still finishes, or rolls back, the one service that it is replacing. The others are not affected. |
| Operator | @Vinhle1710 is proposed. The operator receives the alerts and is the person who clears a stop. |

## Consequences

- A release reaches Production within minutes, and a broken one is rolled back without a person.
- One person can publish and so deploy a reviewed commit. Option 2 is the way back if the team wants a second person.
- The compatibility line is a promise by the publisher. It must not override a required paired image/configuration migration, as demonstrated by [#389](https://github.com/ISYS3462-Squad10HN/customer/pull/389). The smoke check may show that it is wrong, but does not prove that it is right.
- The controller holds a GitHub read token and the keys to the servers. Each server still checks the attestation and the acceptance itself, so the controller alone cannot deploy another image.
- Nothing deploys until [#300](https://github.com/ISYS3462-Squad10HN/customer/issues/300) publishes the image that Testing accepted and signs the acceptance. Discovery also needs Testing to run its normal image.
- Database migrations are not rolled back.

Before the timer starts, the team accepts this record, a reviewed smoke script is installed on each server, and one real rollback is verified.

## Affected requirements / contract entries

Supports DEP-M02 and DEP-U01 to U05 through [#75](https://github.com/ISYS3462-Squad10HN/customer/issues/75), [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207) and [#300](https://github.com/ISYS3462-Squad10HN/customer/issues/300). No CP–PP or PMS contract entry changes. [ADR-003](ADR-003-canary-pre-releases.md) stays: a pre-release never deploys. The behaviour is described in the [production delivery guide](../../infra/production-cd/README.md).
