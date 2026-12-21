# Coordinated first Production Infra release

This candidate adds a **one-time**, separate VM4 bootstrap for two mutually
dependent preflight policies. It does not change single-component dependency
checks, enable the Production timer, deploy backend/web, or touch VM5/PMS,
databases, Kafka, volumes, networking, or the firewall.

## Inputs and rehearsal

- Use the exact gateway and service-registry stable release records emitted by
  the reviewed release workflow for **one SHA on protected main**. The
  [read-only set verifier](production-bootstrap-intake.md) checks eligibility
  of all nine components but is not an approval record or a deploy command.
  Independently approve the plan and original service identities. The guest
  deploy user must be able to verify each private OCI attestation and pull each
  pinned image, plus the readiness image, without printing credential contents.
- On the actual VM4 role use the operator-owned deployment root. The state and
  probe dirs must be mode 0700. Provision a reviewed, bounded, read-only
  production-probes/infra-bootstrap-smoke executable (mode 0500/0700).
  Do not hit routes that write user or Production data. Test actual
  Gateway→Registry discovery and a safe Gateway→backend read via the expected
  private route, not just two local actuator checks. Emit exactly one JSON
  object containing status "passed", scope, registry, registryDigest, gateway,
  and gatewayDigest. The hook receives SHA, Registry ID/digest, Gateway
  ID/digest, scope in that order. Smoke must confirm both candidate identities
  and their integration, not echo the arguments without proving the path.
- The 0600 approval JSON has exact keys schema (1), role ("infra"), review
  (review evidence ID), scope (smoke evidence ID), smokeSha256, expires (integer
  UTC Unix timestamp within 24 h), release ({serviceRegistry, apiGateway} with
  the unchanged release objects), and targets. Targets has keys
  service-registry and api-gateway, both mapping to { id, composeHash }. Record
  the reviewed actual current Compose project/service/config hash. An ID must
  be the exact 64-character existing container ID or "none" only for a truly
  empty service slot. Do not delete or relabel conflicting old containers to
  manufacture an empty or trusted slot.
- Execute `bash scripts/release/bootstrap-infra.sh REGISTRY_RECORD GATEWAY_RECORD APPROVED_SHA OWNED_APPROVAL`
  under the **same guest principal** planned for deployment. First rehearse with
  an isolated Infra-equivalent host using real Docker Compose. Verify unsafe
  approvals cause no apply, Gateway readiness/route failures stop only the two
  new candidates as applicable, and no healthy baseline appears unless both
  succeed. Test a subsequent single-component normal release against the first
  pair record and verify its exact previous managed image can be restored.
- Preserve existing deployment-root ownership and private connectivity. Neither
  an unknown old peer nor the four unrelated canary tags is proof of a coherent
  first release. Do not publish a coordinated baseline as a full fleet release
  until all expected service roles have observed receipts and health.

On success the script writes one atomic `infra-first-pair.json` as the fallback
baseline for either component. Normal `deploy.sh` reads that first pair only
when its per-component managed record doesn't yet exist, and takes a shared
Infra lock against concurrent bootstrap. Later selective deploys record normal
per-component receipts. On failure it only attempts to stop candidates proved
to have the expected image ID and Compose identities, and never restores old
unmanaged images. A host crash or aborted Docker daemon can leave a candidate
needing reconciliation; do not assume automatic cleanup ran.
