# ADR-006: Operator-approved Testing rollback rehearsal

- **Status:** proposed; neither implementation nor operational approval is recorded by this document
- **Date:** 2026-12-31
- **Deciders:** Testing/deployment owner and independent deployment reviewers; decisions pending
- **Tracking issues:** [#229](https://github.com/ISYS3462-Squad10HN/customer/issues/229), [#388](https://github.com/ISYS3462-Squad10HN/customer/issues/388)

## Context

[Testing CD](../../scripts/deploy/testing/README.md) applies signed protected-main candidates to the isolated VM6. It automatically restores the previous images when a new candidate fails, and holds unresolved recovery in the journal. It has no supported rollback of an already accepted release. [Production CD](../../infra/production-cd/README.md) has the same failure-recovery principle and a deliberately operator-approved, one-shot rollback rehearsal before a new release is committed. Production remains governed by [ADR-004](ADR-004-automatic-production-delivery.md).

The team wants the same rehearsal semantics in Testing without copying Production topology, accounts, signing trust or deployment configuration. This is a proposal for review, not an authorization to change the current operational setup.

## Options considered

| Option | Trade-off |
| --- | --- |
| Keep the existing failed-update recovery only | No new source or authority, but cannot intentionally demonstrate a healthy candidate returning to the prior checkpoint. |
| Add one operator-approved, one-shot rehearsal to Testing before committing a normal signed candidate | Exercises the existing recovery checks without adding another release lane or weakening proof of provenance. Proposed. |
| Add general rollback of an already accepted release | Requires a distinct scope, history and recovery-state design. Not proposed as part of future parity. |

## Proposed decision

Keep the existing normal Testing release and rollback behavior. Add only an optional rehearsal that the authorized Testing operator explicitly approves for one exact signed, image-changing normal candidate and its verified active baseline. It is off by default. The normal unattended path cannot authorize a rehearsal. Retrying the same candidate, restarting or processing a newer candidate must never trigger it a second time from the same authorization.

Keep the existing target identity, isolation, protected-main CI proof, signature, provenance, exact base, image, readiness, ingress, registration and fixture checks. No new signing lane, stale replay, state-pointer edit, network or permission change, database rollback, or Production behavior change is in scope. Release authorization and migration compatibility checks remain unchanged. An unverified or unhealthy baseline, incompatible configuration or data, a zero-image candidate, or a mismatched/expired approval must not start a rehearsal.

The rehearsal is complete only after the new candidate has passed the existing verification, the unchanged prior checkpoint is restored through the existing recovery semantics, and the existing recovery checks establish its exact image state and health. It does not publish the candidate as the active release. A later ordinary signed apply is a distinct deployment; a rehearsal receipt is not a deployment receipt. An unsuccessful rehearsal or uncertain outcome must remain visibly unsuccessful or held, never silently turn into a normal successful deployment.

The reviewed implementation must make authorization consumption and recovery intent durable before the affected state transition; a storage failure prevents that transition. Interruption or failure at any boundary must be recoverable through the existing verified recovery path or remain explicitly held for the operator. A fresh candidate, worker restart, retention job or failed report cannot clear a hold. A completion record must be durable and attributable to the actual verified result; missing or ambiguous evidence fails closed. Ordinary replay protections remain in force.

### Proposed operator handoff (decision requested)

Use two separate, protected local operator records, not a rehearsal flag or an input to ordinary release intake. The existing Testing operator supplies both records through the existing approved maintenance boundary. The guest transaction and the separate [rehearsal ledger](../../scripts/deploy/testing/rehearsal_ledger.py) consume and reconcile them; ordinary intake cannot create, amend or supply either record.

- **Request:** one unique decision ID and expiry, Testing target, exact signed baseline and candidate identities, common nonsecret configuration revision, and expected changed-image scope. The guest verifies the signed pair, actual baseline and scope under the existing deployment lock before durably consuming the decision. A mismatch, malformed record or reused decision never falls back to ordinary apply.
- **Disposition:** a separate operator record for the same consumed decision, exact pair, verified restored baseline and durable rehearsal terminal, with its own unique disposition ID. Only authoritative reconciliation of that exact disposition in the ledger releases the hold. An unsuccessful rehearsal stays unsuccessful; unresolved recovery or ambiguous persistence cannot be disposed as verified recovery.

**Decision required before implementation:** the Testing/deployment owner and independent deployment reviewers must confirm that the existing authorized operator can provide both attributable records at a protected local location that ordinary intake cannot write or select. Verify its ownership, provenance and separation from deployment state through the current approved authority. No new account, credential, signer, permission, trust boundary, entry point or live action is approved here; the exact private location is an operator decision, not a repository setting. If the current boundary cannot establish the separation, keep rehearsal off. Once the handoff is agreed, review the caller and synthetic entry-point cases separately before any installation or exact-pair operational approval.

### Proposed minimal maintenance and preparation extension (review required)

The existing failed-update maintenance invocation and ordinary intake reach the same guest apply interface; the controller ordinarily signs and immediately submits. The [2 January follow-up](https://github.com/ISYS3462-Squad10HN/customer/issues/229#issuecomment-8297454043) agrees to review a minimal extension, not an operational action. Preserve the existing administrator, deployment identity, signing trust, routes and ordinary transport protocol.

- The proposed local-only maintenance selector on the existing guest apply interface has begin, recover and dispose operations. The existing administrator opens the selected fixed root-only protected record before changing to the existing deployment identity. The inherited read-only descriptor must independently match the root-controlled location and exact record snapshot; no path, descriptor selection or operator record is accepted from ordinary transport. The proposed source uses this existing root authority only, not a new credential. Synthetic entry-point tests must verify that all normal intake modes fail closed while an operator record is armed or a rehearsal remains held. No command for installation or live invocation is authorized here.
- Root-controlled enrollment identifies the fixed protected record locations and verified nonsecret installed configuration revision with a private fingerprint of the existing effective settings and controlled configuration inputs. The fingerprint is never printed. A precommissioned private ledger is required once enrolled; ordinary intake cannot create it or release a missing/invalid/held ledger. Record publication/removal and the approved operator transaction must share the existing protected maintenance and exclusive deployment boundary; the draft rechecks the snapshot before durable transitions as additional protection. The request explicitly confirms reviewed rollback-compatible data/images, binds the exact signed pair and expiry, and requires all seven actual image differences and unchanged configuration/fixture profile.
- Controller preparation must preserve exact signed material privately before submitting it, with normal unattended delivery held and no alternate signer or release lane. The existing authenticated transport retains a bundle before invoking ordinary apply. With the guest operator request armed, ordinary apply must refuse before any replacement, never acknowledge activation or select the request. The separately reviewed existing operator transfer/retention procedure must establish the exact inbox bundle before maintenance; a refusal or retained bundle is not a deployment receipt. No new transport verb, route, privilege or private endpoint is proposed.
- The rehearsal adapter verifies original retained signed baseline and candidate manifests, complete accepted image/source metadata, exact archived image identity and active checkpoint, configuration fingerprint and current runtime registrations, readiness and dependent fixture routes. It consumes the decision durably before loading or replacing candidate images; it restores the baseline without committing a candidate receipt. Interruption leaves a durable hold and permits only same-pair baseline recovery, requiring a separate exact terminal disposition. Both the deployment and inbox locks protect the pair from ordinary intake/retention. A matching private on-disk configuration fingerprint is insufficient: the adapter also refuses a mismatched generated image/profile overlay, missing or stale Compose service configuration hashes on current containers, or mismatched root-controlled direct file mounts/content on running services. If all baseline images remain running after a failed pre-replacement check, the adapter verifies rather than recreating them; a stale effective configuration remains held. An unreadable protected record or ledger is a hold, not absence. Actual owner-reviewed data/migration compatibility (including exited initializer evidence), supported protected invocation, exact signed preparation/transfer and independently reviewed operational result remain prerequisites.

## Verification plan (not executed)

Use only synthetic manifests, state and fixtures in PR tests; do not contact a real guest or change configuration. Hosted CI and independent review are required before considering installation on Testing.

| Case | Required result |
| --- | --- |
| Normal valid candidate without rehearsal approval | Existing release success and existing failure rollback unchanged. |
| Correct single-use approval, matching healthy baseline and verified image-changing candidate | Candidate passes all required verification; previous checkpoint is verified after recovery; no candidate activation or false deployment receipt; exactly one rehearsal receipt. |
| Absent, stale, reused, mismatched or unauthorized approval; zero-image candidate | No rehearsal. No approval may be inferred from ordinary signed release metadata. Invalid explicit rehearsal requests fail closed. |
| Invalid release signature, base or image identity; unhealthy baseline or incompatible migration | Reject before replacement; ordinary boundaries unchanged. |
| Candidate verification or previous-image recovery fails | Never record rehearsal success; preserve truthful recovery/hold status and require operator reconciliation. |
| State persistence fails or process interruption before/during/after replacement or recovery, including before completion record | No unrecorded transition or repeated rehearsal; next reconciliation verifies the actual state or retains a hold; no false success. |
| Simultaneous/duplicate invocation, retention or new candidate during unresolved recovery | Existing exclusivity and retention safety hold; no later release supersedes unresolved state. |
| Subsequent ordinary valid signed release after completed rehearsal | Same approved release path and authenticated boundaries as before; no reuse of rehearsal approval. |

An eventual separately authorized Testing rehearsal must record its exact candidate and baseline revisions, sanitized nonsecret image identity/verification summary, candidate and recovery health/registration/route results, operator disposition and terminal state under #229. Until those real records exist, synthetic CI is implementation evidence only. Keep private logs and secrets out of the issue and no raw diagnostic dumps in repository evidence.

## Separate decision for the historical #389 hold

[PR #501](https://github.com/ISYS3462-Squad10HN/customer/pull/501) integrated the backward-compatible image-only Stage 1. The actual accepted signed Stage 1 deployment and its healthy route evidence are recorded under #388/#229. That proves the deployed checkpoint, not a successful rollback of it. A rehearsal against the **next** candidate only proves recovery to its then-active baseline, never retrospective proof of the historical rollback.

The historical path requires verified active and previous signed identities and their matching compatible configuration, affected service and dependency health, current registry registrations, dependent browser-facing routes, recovery after rollback and verified restoration of the active Stage 1 state. Record exact nonsecret evidence and actual reviewer disposition in #388/#229. Do not edit checkpoint pointers, replay stale bundles or weaken the checks.

On 1 January 2027 all four reviewers agreed the replacement criterion: [Hùng's confirmation](https://github.com/ISYS3462-Squad10HN/customer/pull/389#pullrequestreview-6584057123) and [Nam's consolidation of Khôi, Phong and Hùng's replies](https://github.com/ISYS3462-Squad10HN/customer/pull/389#pullrequestreview-6584080191). Only if the historical signed pair cannot be recovered through an approved path may a separately reviewed, operator-authorized signed Testing rehearsal replace the historical evidence requirement. It must actually replace and restore **all seven registry-client images** against one verified, compatible configuration revision and record the matched image/configuration identities, current registrations, health, dependent routes and sanitized logs under #388/#229. A rebuilt revision, synthetic artifact or healthy delivery without restoration is not that evidence. Confirm historical pair availability before choosing the alternative.

The four-peer agreement is an acceptance criterion, not approval of the proposed operator handoff above, a specific candidate, an operational procedure or deployment. Until separately reviewed actual evidence satisfies the hold and the remaining review is resolved, [#389](https://github.com/ISYS3462-Squad10HN/customer/pull/389) remains unmerged, the existing log protection remains in place, and [#477](https://github.com/ISYS3462-Squad10HN/customer/issues/477) remains deferred.

## Consequences and affected requirements

- Testing would demonstrate the same pre-commit recovery behavior as Production, while its isolated VM6 topology, separate synthetic data, signing trust and release lane stay intact. Production is unchanged and its acceptance gates in ADR-004 still apply.
- The rehearsal adds no ongoing timer or separate deployment lane. It requires independent review, then explicit operator approval and actual Testing evidence. It does not turn Production delivery on.
- Supports DEP-M02 and DEP-U01 to U05 through #229 and #388/#389, with no Customer, Provider or PMS contract change. Verification remains local/synthetic until a separately authorized actual rehearsal. The requirements references are taken from the existing deployment ADR; no new assignment requirement is asserted.
