# First Production bootstrap and verified release gate

This is the rule for every Production rollout. [ADR-004](../../docs/decisions/ADR-004-automatic-production-delivery.md) proposes to replace the approval file with one approval in GitHub per release and checks by the [automatic production controller](../../infra/production-cd/README.md). It is not accepted, and that controller stays off until it is. The controller runs the same smoke script under the contract below, with one more phase, `baseline`, for the running build before it is replaced.

This supersedes the first-bootstrap patch without smoke. It builds on the existing runbook in production-first-bootstrap.md, including exact reviewed coherent revision, one canary, no automatic timer, and no fabricated prior release.

Every Production approval (bootstrap or normal upgrade) also requires "smoke": {"scope":"REVIEWED-SCOPE-ID","sha256":"<sha256 of guest-local release-smoke>"}. Review the actual script and environment access separately. Install as the deploy operator's mode-0500/0700 regular executable at $ROOMSCANNER_DEPLOY_ROOT/production-probes/release-smoke (directory mode 0700). No symlinks. Missing/wrong SHA refuses before Compose apply and is checked again at execution. Set ROOMSCANNER_REQUIRE_PRODUCTION_APPROVAL=1 in the production launcher.

The local script receives seven arguments: phase (bootstrap, forward, rollback), component, exact running Compose container ID, OCI manifest digest, full commit, version, and approved scope label. It receives an otherwise empty environment except PATH/HOME, no arguments containing secrets, and wall-time bounded to 45s plus 2s hard kill (stdout capped at 4096). Read private test configuration locally with operating-system ownership/modes; never print it. Success means exit 0 with exactly one JSON object containing status "passed" and keys component, container, digest, phase, scope, status matching those args. Review the hook for the actual host before enablement. Do not use an echo-only fixture outside tests.

Until sign-in works on Production, the reviewed hook is [release-smoke](release-smoke). It needs no account and writes nothing. For ten seconds it checks that the exact approved image is running without a restart, and that the service reports `UP` for everything it has a health check for, such as its database and Redis. For web, the start page must be the RoomScanner portal, and an unknown path must get the answer that only the RoomScanner gateway gives, so a maintenance page or another server behind the proxy fails. This is not an integration test: it does not notice a broken feature in a service that still reports `UP`. Once customers can sign in on Production, add an authenticated read-only request through the real route to its `use` function, and review the script and its hash again.

Production independently checks the candidate container ID/running flag and exact local image ID corresponding to the approved OCI digest immediately around the smoke test. Only after readiness AND smoke pass is the canonical record atomically replaced. A bootstrap failure never writes the record and only the exact proved new failing target may be stopped. Rolling forward failure restores the recorded official target and independently checks its readiness and rollback smoke; if the rollback smoke fails, the script reports automatic rollback failed and the old record remains unchanged. Real cross-host dependency and route health are host-specific prerequisites; keep the timer disabled until end-to-end rehearsals pass.

### Offline readiness helper

Before approving a rollout, stage the digest-pinned curl readiness image on
each of the four Production VMs through the authorized private image path. It
is an operational dependency, not one of the nine Customer release images.
Run the actual deploy principal’s offline preflight on each target. Both
Production entry points refuse a missing or unusable helper before replacing
any service, without fetching the helper from a public registry. This
preflight does not authorize installing or validating Customer image bytes.
