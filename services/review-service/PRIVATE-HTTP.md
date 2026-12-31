# Private My reviews integration (#88, #100)

This slice connects the five [pinned private review operations](https://github.com/ISYS3462-Squad10HN/api-contract/blob/554225a3/API%20contracts/customer-portal.openapi.yaml) to the normal signed-in portal. It changes neither the public feedback catalogue nor the Provider ratings/feed contracts. It does not set a Testing or Production activation flag.

- My reviews lists only the customer's active reviews, with a customer-bound cursor; edit and archive recheck ownership in storage. The one-primary adapter is opt-in and only valid when that primary contains the complete owned list. No incomplete index, fallback shard or unauthenticated request can serve a private list.
- On a confirmed Trips order, the customer can draft a review. The UI says that eligibility is checked on submission; it does not infer approval from the browser clock, Commerce's date or the absence of a review ID. The existing create POST is the authoritative check. It requires the trusted consumer to be caught up and repeats the eligibility decision with the row locked before inserting. The CP-only `503 REVIEW_ELIGIBILITY_UNAVAILABLE` code is a known refusal before mutation. A generic 503, lost response or gateway timeout is still uncertain; distinguish these from an explicit 422 eligibility refusal. Drafts remain available to retry manually or reconcile in My reviews.
- The gateway verifies the Identity bearer and revocation, replaces caller-supplied internal headers, and sends a dedicated Reviews credential only on the private hop. Both gateway and service enforce identity encoding and the inclusive 256 KiB byte limit before mutation. The service rejects duplicate JSON keys and does not return an internal record or exception. Private responses are not cached. The browser and all ingress layers avoid automatically replaying mutations.
- Reads handle words-only comments. The original 10,000-character write ceiling stays enabled along with the 1,000-word limit until V3, compatible readers and the coordinated separate words-only rollout are verified.

## Disposable signed-in development

Use a disposable local stack with Identity registration/sign-in already configured (directory and both account shards, matching Identity signing key, and a synthetic account), and the normal non-demo Commerce routes when testing Trips. Start the Review database, stop Review writers and apply [V1, V2 and V3](PERSISTENCE.md) to the complete local `review` primary using the existing migration procedure. The runtime checks the required V1–V3 schema before it serves private data; this is not proof of a complete multi-shard list. Do not apply these SQL files to any other database. Do not enable this overlay with an incomplete shard or with production data.

Provide separate random local values of at least 32 bytes for `ROOMSCANNER_REVIEWS_GATEWAY_SECRET` and `ROOMSCANNER_REVIEWS_CURSOR_KEY`, plus the existing local `ROOMSCANNER_IDENTITY_ACCESS_KEY` and `GATEWAY_REDIS_PASSWORD`. Do not put these in source or in the web build. Add [the local override](../../infra/compose.private-reviews-local.yml) last to the Compose files of the disposable signed-in stack, and rebuild web, gateway and Reviews. The override selects the standard portal, not the demo browser. For a Vite development server in an otherwise configured stack set `VITE_PRIVATE_REVIEWS=true` before startup. The equivalent private-route flags are `GATEWAY_PRIVATE_REVIEWS_ENABLED=true`, `REVIEWS_PRIVATE_HTTP_ENABLED=true` and `REVIEWS_STORAGE_SINGLE_PRIMARY_ENABLED=true`.

Without a caught-up trusted Kafka consumer, existing active reviews can be listed, read, edited and archived, but create fails closed. Only for an authorized disposable create run, apply the Commerce V20 migration in the existing `commerce` profile, enable the local `COMMERCE_REVIEW_EVIDENCE_ENABLED=true` producer and keep the consumer off. Follow [the eligibility topic and catch-up rules](FOUNDATION.md#consumer-startup-and-recovery-100): capture every partition's committed offset before the resend, run the authoritative synthetic Commerce resend, confirm the zero-pending query and capture the offsets again. The Compose overlay passes these process environment settings to Reviews:

| Setting | Value for a disposable replay |
| --- | --- |
| `REVIEWS_ELIGIBILITY_KAFKA_ENABLED` | `true` only after recording the other three settings; defaults to `false`. |
| `REVIEWS_ELIGIBILITY_KAFKA_RESEND_STARTED_AT` | Recorded UTC resend start instant; blank by default. |
| `REVIEWS_ELIGIBILITY_KAFKA_RESEND_START_OFFSETS` | Complete pre-resend committed end offsets, `0:<offset>,1:<offset>,2:<offset>`; blank by default. |
| `REVIEWS_ELIGIBILITY_KAFKA_RESEND_END_OFFSETS` | Complete post-resend committed end offsets, same format; blank by default. |

Recreate only the local review-service with those settings in the same Compose stack. The separate `/actuator/health/reviewEligibility` probe must become 200 before testing create; 503 means eligibility is unavailable, not a failed ownership check. Do not invent an offset vector, reuse a stale receipt or enable either flag in Testing or Production. A manual database row or a fixture can verify application code, not real eligibility delivery.

## Acceptance and rollback

Use two synthetic signed-in accounts to verify pagination, owned detail, edit, archive, refusal of foreign ownership and stale sessions, and a confirmed stay with an accepted and refused creation. Test a lost reply without an automatic replay, a duplicate, 413/415 before dispatch and exact-once UI handling after renewal. Check rendered desktop, narrow layout and keyboard focus. Record the actual broker replay/catch-up, independently reviewed exact revisions, migration receipt and signed Testing under [#88](https://github.com/ISYS3462-Squad10HN/customer/issues/88) and [#100](https://github.com/ISYS3462-Squad10HN/customer/issues/100). No synthetic check closes a deployment or partner acceptance task.

For rollback, first disable review entry points in the browser and private gateway routes. Preserve stored reviews, archives, the safe reader and V3; do not truncate data or revert a reader that would lose longer text. Retain or restore Kafka projection evidence following the authoritative resend procedure before re-enabling creation.

AI-assisted implementation. The repository owner must run and independently review the affected checks before release.
