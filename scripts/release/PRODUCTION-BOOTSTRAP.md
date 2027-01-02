# First Production bootstrap and verified release gate

This is the rule for every Production rollout for now. [ADR-004](../../docs/decisions/ADR-004-automatic-production-delivery.md) will replace the approval file with one approval in GitHub per release for the [automatic production controller](../../infra/production-cd/README.md). That controller is still switched off in code. It runs the same smoke script under the contract below, with one more phase, `baseline`, for the running build before it is replaced.

This supersedes the first-bootstrap patch without smoke. It builds on the existing runbook in production-first-bootstrap.md, including exact reviewed coherent revision, one canary, no automatic timer, and no fabricated prior release.

Every Production approval (bootstrap or normal upgrade) also requires "smoke": {"scope":"REVIEWED-SCOPE-ID","sha256":"<sha256 of guest-local release-smoke>"}. Review the actual script and environment access separately. Install as the deploy operator's mode-0500/0700 regular executable at $ROOMSCANNER_DEPLOY_ROOT/production-probes/release-smoke (directory mode 0700). No symlinks. Missing/wrong SHA refuses before Compose apply and is checked again at execution. Set ROOMSCANNER_REQUIRE_PRODUCTION_APPROVAL=1 in the production launcher.

The local script receives seven arguments: phase (bootstrap, forward, rollback), component, exact running Compose container ID, OCI manifest digest, full commit, version, and approved scope label. It receives an otherwise empty environment except PATH/HOME, no arguments containing secrets, and wall-time bounded to 45s plus 2s hard kill (stdout capped at 4096). Read private test configuration locally with operating-system ownership/modes; never print it. Success means exit 0 with exactly one JSON object containing status "passed" and keys component, container, digest, phase, scope, status matching those args. Review the hook for the actual host before enablement. Do not use an echo-only fixture outside tests.

The reviewed hook is [release-smoke](release-smoke). Its application checks use the named Production `vm-link` network for backend and infrastructure services and `edge` for web, never a private egress attachment. A revised hook must receive a new reviewed pinned digest through the existing approval path before installation or use; this source change does not replace the installed hook or existing production approval. Automatic Production delivery requires both of its parts in every phase: before a deployment, after it and after a rollback. The hook fails if either part is missing.

- **Health, without an account.** For ten seconds the exact approved image must run without a restart, and the service must report `UP` for everything it has a health check for, such as its database and Redis. For web, the start page must be the RoomScanner portal, and an unknown path must get the answer that only the RoomScanner gateway gives. This part is supplementary and never enough on its own.
- **Signed in.** A test account signs in, reads its own profile and signs out. Identity, the gateway and web are checked through the new container itself, so for web that is the whole customer route. For every other service, the hook uses the address in the account file. That shows that customers can still sign in, but not that the new service answers signed-in requests.

The hook ends its session and changes nothing else. It does not prove that a customer can search or book.

Install the test account as `release-smoke-account.json` next to the hook, with mode 0600 and the same owner. The hook refuses a link, another owner, or a file that others can read. Never commit this file or copy its content into an approval, a log or an issue.

```json
{"url": "http://PRIVATE_ADDRESS:PORT", "email": "TEST_ACCOUNT_EMAIL", "password": "TEST_ACCOUNT_PASSWORD", "customerId": "TEST_ACCOUNT_CUSTOMER_ID"}
```

- `url` is where the other services' check signs in. The backend VMs cannot reach the gateway, so they use the Identity on the same VM, `http://PRIVATE_ADDRESS:8081`. The infrastructure VM uses its gateway, `http://PRIVATE_ADDRESS:8080/api`.
- `customerId` is the account's ID from its own sign-in answer. The hook fails if the sign-in gives no usable access token, or if the sign-in or the profile belongs to another customer.
- Use an activated customer account that holds no personal data and has no other use. Identity needs registration, sign-in and the profile enabled.
- Give each server its own account, with an email address that nobody can guess. Keep that address as private as the password. Five wrong passwords within a minute, from anywhere, lock an account for 15 minutes. While it is locked, `sign-in answered 423` fails every check. If that happens during a deployment, the rollback cannot be verified either, and the server stops until a person clears it.
- One run sends two requests to `/api/auth` through the gateway, which allows ten a minute from one address. Set `GATEWAY_TRUSTED_PEERS` first. Otherwise all customers share that limit with the check, and a busy minute can fail a good release.

A version without sign-in cannot pass, so automatic delivery cannot install the first version that has it. That first rollout is manual and needs its own authorization.

Production independently checks the candidate container ID/running flag and exact local image ID corresponding to the approved OCI digest immediately around the smoke test. Only after readiness AND smoke pass is the canonical record atomically replaced. A bootstrap failure never writes the record and only the exact proved new failing target may be stopped. Rolling forward failure restores the recorded official target and independently checks its readiness and rollback smoke; if the rollback smoke fails, the script reports automatic rollback failed and the old record remains unchanged. Real cross-host dependency and route health are host-specific prerequisites; keep the timer disabled until end-to-end rehearsals pass.

### Offline readiness helper

Before approving a rollout, stage the digest-pinned curl readiness image on
each of the four Production VMs through the authorized private image path. It
is an operational dependency, not one of the nine Customer release images.
Run the actual deploy principal’s offline preflight on each target. Both
Production entry points refuse a missing or unusable helper before replacing
any service, without fetching the helper from a public registry. This
preflight does not authorize installing or validating Customer image bytes.
