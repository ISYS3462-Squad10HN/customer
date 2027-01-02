# Production first-release verification (read-only)

This checks eligibility for RoomScanner's first managed release. It does **not**
install a timer, start any VM or service, or authorize applying the release.
A separate reviewed installer and target-local verification remain required.

## Individual service releases

After a successful published release run, the default branch workflow
[`production-candidate.yml`](../../.github/workflows/production-candidate.yml)
verifies one candidate with `python3 scripts/release/verify-bootstrap-set.py --service-run RUN_ID`.
Each tag gets its own run even when several tags share a commit. The workflow
reads the exact run, tag and archive, checks the hosted image attestation and
retains a candidate record for 14 days. Public candidate attestation evidence contains only
release provenance, never a signed Production approval bundle or image layers.
The export uses only the authenticated release-verification bundles, refusing
a different image, digest or predicate before publication.
It has no guest credentials.
The candidate is evidence only. Never use it as a reviewed policy or a command
to apply an image. Recheck the current tag and target baseline before promotion.

The workflow also checks existing published tags when this configuration first
merges to main, every six hours, and on manual dispatch. It selects the highest
stable semantic version separately for each component. If that tag has no
successful latest release run, it waits for a later check and does not select an
older tag. Each candidate is independently verified against its matching run.
Scheduled catch-up skips a release attempt only when the same-repository main
candidate workflow already completed successfully and has more than a day of
evidence retention left for the same verifier policy. The artifact name binds
the release run, its attempt and a fingerprint of the workflow and verifier
files. A matching name from another workflow does not qualify. A partial
workflow failure may repeat otherwise successful jobs. Manual dispatch can
always recheck; a cache hit is never deployment authorization.

## First ordinary sign-in: source evidence only

The [five-VM guide](../../infra/five-vm-layout.md#turn-on-sign-in) describes the
separately authorized first supervised sign-in rollout. This mixed-version,
coordinated rollout is not the cold nine-component bootstrap above or an
ordinary rolling upgrade. On the trusted verifier, the existing selector can
inspect its private plan with
`python3 scripts/release/verify-bootstrap-set.py --first-sign-in-plan /private/reviewed.json`.
This checks plan shape and exact published candidate source, release archive
and OCI signature, not deployment eligibility.

The owner-only plan contains schema `1`, repository, UTC `expires_at`, the
baseline claim `"sign-in-route-absent"`, and a `review` object with `owner`,
a different `reviewer`, and an exact GitHub review reference. The `releases`
map pins precisely Identity, Gateway and Web (each entry's commit, stable
version, digest, release run and artifact IDs). The `prior` map carries the
existing canonical component/version/commit/image/digest record for each of
backend A, backend B, Infra and Web. It refuses other target scopes, unsupported
baseline claims, mismatched prior Identity records and non-descendant candidates.

A review reference and a baseline claim are not authenticated by this selector.
The non-authorizing source-evidence result always has `approval_verified`,
`prior_state_verified` and `apply_authorized` set to false. The actual prior
running images, configuration, backups/migrations, reviewed ordered
manual execution and rollback, private transfer and sign-in acceptance remain
separate. Do not use this result as an approval, a managed bootstrap baseline or
a release request. The native deployer still refuses coordinated single-component
apply; this check does not add an execution path or change automatic delivery.

## Boundary and procedure

1. On the trusted egress-side verifier, use Python 3.10+ and a GitHub CLI that
   supports `gh attestation verify`. Reuse the installed Customer CI/CD GitHub
   App for scoped, read-only release metadata, Actions artifacts and attestation
   evidence. The App must not receive SSH or guest deploy rights. Provision
   separate, approved read access to the nine private GHCR packages; App metadata
   access does not prove that the verifier can fetch the registry manifest. Keep
   credentials in the verifier's protected service environment/credential store,
   never in the policy, a shell argument or logs. Run with a fixed, trusted
   `PATH` and isolated, owner-controlled CLI/registry credential directories.
   Prove both read paths by verifying one exact released digest without applying
   it. No SSH keys, Docker socket, or deploy rights are needed on the verifier.
2. After the full set is independently reviewed, authenticate the local
   request by installing the reviewed JSON policy below in a trusted,
   owner-controlled directory. Owner must match the verifier process and file
   mode must be 0600. Choose a UTC expiration at the review window's end. Do
   not generate a policy by blindly approving tags or listing latest releases.
3. Run `python3 scripts/release/verify-bootstrap-set.py /private/reviewed.json`.
   Exit 0 produces one receipt with all nine records and target role mappings.
   Anything missing or inconsistent fails closed, prints no receipt, and
   leaves every host untouched. The receipt never grants apply permission.
4. Keep the isolated controller on its private VM routes. This executable is
   for the approved egress side; do not add a controller default route to use
   it. A scheduled caller, if separately reviewed, should run the one-shot
   verifier against the reviewed pin rather than select GitHub's latest tags.
   Transfer any receipt through an independently authorized handoff and
   ignore old receipts after any verification failure. In particular, don't
   treat a redirected or partial output file as a deploy request.
5. The apply side must independently verify the exact OCI digest, signer and
   source in the target's trust context through its approved registry path,
   then enforce exact role, bounded bootstrap, data/peer checks and a real
   cross-service smoke before recording a baseline. Identity and Reviews must
   be checked on both backend VMs. VM5 (PMS) is not a deploy target.
   The [one-time Infra pair bootstrap](bootstrap-infra.md) is a separate
   target-local operation and requires its own approval. This selector does
   not apply either target script, schedule a release, or verify live guests.

## Reviewed policy format

Top-level fields: `schema` (integer `1`), `repository` (exactly
`ISYS3462-Squad10HN/customer`), `commit` (40-character lowercase protected
main SHA), `expires_at` (UTC `YYYY-MM-DDTHH:MM:SSZ`), and `components`.

`components` must map exactly these keys: `service-registry`, `api-gateway`,
`identity-service`, `discovery-service`, `commerce-service`, `event-service`,
`notification-service`, `review-service`, `web`. Each entry has exactly:
`version` (canonical stable `vX.Y.Z`), `digest` (reviewed immutable GHCR
`sha256:<64 lowercase hex>`), `run_id` (positive integer), and `artifact_id`
(positive integer). Component versions may differ, but all releases, runs,
the archived records and OCI attestations must identify the one `commit`.

The verifier checks commit ancestry on main; current stable release and tag
target; exact successful Customer release workflow and artifact identity;
archived JSON checksum and exact pins; then hosted OCI attestation identity.
Run `python3 scripts/release/test-verify-bootstrap-set.py -v` to exercise the
command end to end with a fake GitHub CLI. The mocks do not assert live OCI,
GitHub permission, package availability, guest routing, or deployment.

## Isolated targets

Install the reviewed verify-image.sh alongside both deployment scripts. On
isolated guests, provision production-trust/roots.jsonl separately from the
release channel using the trusted output of gh attestation trusted-root.
Refresh the trust file independently as signing keys rotate. The deployment
root, production-trust and production-evidence must be operator-owned mode
0700 directories. Use mode 0600 for the files.

Stage the exact registry manifest bytes and GitHub attestation bundles as
production-evidence/HASH.manifest and production-evidence/HASH.jsonl where
HASH is the 64-character digest without the algorithm prefix. Stage the
matching image in Docker separately before applying. No registry token is
needed on the guest. The verifier checks the manifest hash, hosted signer,
source revision, tag and signed package name. When production-trust exists,
invalid or missing evidence stops the deployment without online fallback.
Guests without that directory retain the existing online verification path.
