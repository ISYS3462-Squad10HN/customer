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

## Future fixture acceptance (pending design and source review)

The ADR states the behavior, but reviewers must still agree how the existing authorized Testing operator records exact single-use approval, and how rehearsal consumption, recovery intent and terminal evidence are distinguished durably from ordinary deployment state across restart. Until that decision, do not add executable privileged paths, enable flags, change trust, or claim the proposed tests have passed.

The implementation PR must provide a synthetic entry-point test for each ADR scenario. In particular: one exact approved image-changing candidate; absence, expiry, mismatch, reuse and malformed approval; duplicate/concurrent attempts; failure to persist at each transition; process interruption at every boundary and restart; wrong signature/base/image; no-image candidate; candidate or recovered-baseline verification failure; retention during nonterminal recovery; subsequent ordinary signed delivery with unchanged behavior. A rehearsal terminal must never activate the candidate, masquerade as deployment success, or erase an unresolved recovery hold. Synthetic tests must not exercise real signing material or a VM.

The [#389](https://github.com/ISYS3462-Squad10HN/customer/pull/389) already-accepted Stage 1 rollback evidence remains a separate reviewed decision under [#388](https://github.com/ISYS3462-Squad10HN/customer/issues/388) and #229. These regression fixtures and any future next-candidate rehearsal are not that evidence.
