# CP #229: Testing rollback rehearsal fixture scaffold

Related [#229](https://github.com/ISYS3462-Squad10HN/customer/issues/229). This draft accompanies [proposed ADR-006](../docs/decisions/ADR-006-testing-rollback-rehearsal.md). The Production rehearsal described there is an existing but disabled implementation; nothing here activates it or changes Testing.

## Existing behavior under test

The new tests in [Testing fixtures](../scripts/deploy/testing/test_apply.py) exercise the ordinary `transact` entry point with a synthetic stack, mocked external commands and temporary checkpoint files. They supplement the existing failed-apply tests:

- Unhealthy baseline: no candidate import or container replacement.
- Recovery-journal write failure: no container replacement and the baseline checkpoint remains unchanged.
- Candidate verification passes but checkpoint cannot be committed: exact baseline recovery and route/mode verification; no new accepted revision or retained journal after confirmed recovery.
- Candidate verification passes, checkpoint cannot be committed and original state cannot be verified: keep the journal, refuse to report a current accepted revision, and never record success.

These are regressions for existing recovery primitives, not execution of any rehearsal. File-write failures are synthetic before-write failures; they do not establish crash durability. Linux-specific persistence, locking, process termination, filesystem restart and service behavior require separate verification before deployment.

## Pure observation consistency check

[Observation comparison](testing_rehearsal_observations.py) has no operational caller. It checks only that synthetic supplied image sets cover the expected units, differ between baseline and candidate, match the observed baseline/candidate/restored sets, and leave the active revision at the baseline. [Unit tests](test_testing_rehearsal_observations.py) cover incomplete, mismatched and incorrectly activated observations. An empty mismatch list proves only internal consistency: it cannot verify authorization, signatures, source provenance, readiness, actual recovery, persistence or receipt issuance. Keep these existing trusted checks separate.

## Hard-disabled state model

[The trace model](testing_rehearsal_model.py) and [synthetic tests](test_testing_rehearsal_model.py) describe only fixture records. No deployment, guest/controller startup, authorization, signing or persistence path imports them. They classify no decision, refused, unresolved recovery and an internally consistent complete trace. Exact-pair decision mismatch, previously consumed decisions, interruption at every nonterminal boundary, any simulated write failure, incorrect order, duplicate events, failed candidate/recovery verification and mismatched observations all prevent a consistent terminal. The model cannot perform or authorize a transition, authenticate the existing operator, prove a durable write, or issue a receipt.

The remaining independent source decision is the integration of the existing Testing operator's specifically approved exact-pair one-shot request and its durable recovery and terminal records with the current trusted entry point. Until reviewed, that path is not implemented or activated. Only subsequent explicit operational approval and verified real Testing evidence can establish acceptance; review of this model cannot satisfy #389.

## Proposed decision: keep rehearsal state out of deployment state

**For independent review, not an accepted interface.** One Testing operator owns the request; the existing guest transaction owns its consumption and evidence. Do not repurpose `active.json` (accepted deployment) or `pending.json` (failed/in-flight deployment). Keep the existing deployment lock, transport operations and signing boundary.

| State | What the guest may do |
| --- | --- |
| No request; valid, settled ledger | Run ordinary signed deployment unchanged. A request may come only from the existing protected local operator boundary, never from a release bundle, CI, SSH intake, issue or the deployment-writable ledger. |
| Armed | Match a unique decision ID, expiry, Testing target, exact baseline and candidate, verified manifest identities, expected per-service image identities and nonsecret configuration revision(s). Recheck signed inputs, active baseline, compatibility and health under the lock. Require an actual image change. Malformed, expired, mismatched or already spent requests refuse; never downgrade them to ordinary apply. |
| Consumed / recovery pending | **Before the first replacement**, durably record the spent decision and recovery intent together, in one record: exact pair, baseline recovery inputs, changed services and fixture mode. Never re-arm this decision. Persist verified candidate observations before restoration. After interruption, only reconcile the same baseline under the existing recovery checks or stay held; never apply the candidate again. Expiry does not cancel required recovery. |
| Restored or unsuccessful; awaiting disposition | Keep the active deployment checkpoint at the baseline. Record a durable rehearsal-only terminal, bound to the decision and pair, after exact restored images, configuration, registration, health and dependent routes are verified. Store only allowlisted identifiers and outcomes, never environment values or raw logs. If candidate observations are missing, baseline recovery alone is **not** a successful rehearsal. If the result or a write is uncertain, preserve the hold. |
| Closed | Only an explicit existing-operator disposition of that same decision and terminal releases ordinary intake. Retain the spent ID/terminal even after close. A later independently validated ordinary release is a new transaction, not continuation of the rehearsal. |

A rehearsal-capable installation must distinguish a deliberately initialized empty ledger from lost or malformed state. A missing ledger must not reset spent IDs. The request is read-only to ordinary intake; a private deployment-owned record is not itself proof of operator approval. Use the existing exclusive lock and durable file-plus-parent-directory write pattern; a persistence error, even after rename, is not permission to proceed. While nonterminal or awaiting disposition, refuse an ordinary current-revision answer and new offers, and defer retention of bundles/images. Never delete a hold to reach ordinary recovery. If the site cannot establish that operator boundary or both configuration identities **without changing permissions or trust**, stop here.

**Why this requires a separate result:** the [guest transaction](../scripts/deploy/testing/apply.py) clears a reconciled normal journal and continues. The [transport](../scripts/release/testing_transport.py) reports an ordinary successful intake as applied. The [poller](../scripts/release/testing_poll.py) then requires the candidate to be current; if only the baseline is returned, it offers the candidate again on the next eligible poll. Preserve that deployment invariant. A completed rehearsal is a local terminal, not an `applied` transport success; the disposition hold prevents an unattended retry from activating the candidate. The [poller fixtures](../scripts/release/test_testing_poll.py) demonstrate the retry and the effect of a held current query, not actual operator isolation or crash durability.

For the proposed #389 replacement **only**, an arbitrary image change or one UP registration per service is insufficient. Evidence must show all seven registry clients actually replaced and restored, their matched configuration revisions, registrations for the running instances, readiness and dependent routes on both legs. This interface decision supplies none of that evidence, selects no candidate and does not authorize a run.

## Future fixture acceptance (pending design and source review)

The ADR states the behavior, but reviewers must still agree how the existing authorized Testing operator records exact single-use approval, and how rehearsal consumption, recovery intent and terminal evidence are distinguished durably from ordinary deployment state across restart. Until that decision, do not add executable privileged paths, enable flags, change trust, or claim the proposed tests have passed.

The implementation PR must provide a synthetic entry-point test for each ADR scenario. In particular: one exact approved image-changing candidate; absence, expiry, mismatch, reuse and malformed approval; duplicate/concurrent attempts; failure to persist at each transition; process interruption at every boundary and restart; wrong signature/base/image; no-image candidate; candidate or recovered-baseline verification failure; retention during nonterminal recovery; subsequent ordinary signed delivery with unchanged behavior. A rehearsal terminal must never activate the candidate, masquerade as deployment success, or erase an unresolved recovery hold. Synthetic tests must not exercise real signing material or a VM.

The [#389](https://github.com/ISYS3462-Squad10HN/customer/pull/389) outstanding Stage 1 rollback evidence remains a separate acceptance decision under [#388](https://github.com/ISYS3462-Squad10HN/customer/issues/388) and #229. These regression fixtures and any future next-candidate rehearsal are not that evidence.
