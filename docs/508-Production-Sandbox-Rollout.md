# Production Stripe sandbox rollout for #508

This is the proposed coordinated rollout for [#508](https://github.com/ISYS3462-Squad10HN/customer/issues/508) under [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207). It covers Premium checkout using Stripe test mode. Production PP and PMS booking connections remain outside this rollout.

The [sandbox runbook](../infra/production-cd/stripe-sandbox.md) and [Production bootstrap guide](../scripts/release/PRODUCTION-BOOTSTRAP.md) describe the host checks. Keep automatic delivery disabled. The operator needs independent approval of the exact releases, order, dependencies, smoke checks and rollback scope under #207 before making changes.

## Release scope

The four release records below identify commit `5534f2d67b9363a0433a7918e5c6b3e1f3207f0b`. Each release is marked coordinated. Verify its release attestation and digest on the target host before use.

| Component | Candidate | Image digest |
| --- | --- | --- |
| Identity, both backends | [v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/releases/tag/identity-service/v0.1.0) | `sha256:3d20c006207c1ae3fa0d0f0189cb0ab6c6469aee840bed795a87e46c3e829ee8` |
| Commerce, backend A | [v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/releases/tag/commerce-service/v0.1.0) | `sha256:ae11c571a77a484791be5ae72e18fbc76070e844a1b5a58ce2034e16f309a4e8` |
| Gateway, infrastructure | [v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/releases/tag/api-gateway/v0.1.0) | `sha256:a5987c5875f0b4c380143c09deea9fee9359611bbf33434a6ac3a70a022806e5` |
| Web | [v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/releases/tag/web/v0.1.0) | `sha256:68ee6b06a59af3d0340eed95b853c5f7479e36adc51d4f04ede6e4f074a8567d` |

The current rollback records must be checked again immediately before rollout. Identity v0.0.2 on both backends uses `sha256:9254e56afa329b7d827b19180ed7b3c6c127b17d4f9066cd559aa52397d929ef`. Commerce v0.0.2 uses `sha256:c23677fe75ebddd8a7c6304581148f705399d40fe9153b0d3e05f1fed322a625`. Gateway v0.0.3 uses `sha256:a5a850af71075da272496fad748060440b29d0a8e191c7a88146c11ef104cdd2`. Web v0.0.2 uses `sha256:3fea36c528e75c2b9aa13ad535eca4d7ce88018db98447be40fdc7be00f5d9bf`.

## Preparation and order

1. Confirm the maintenance window and independently review the release records, host roles, dependency probes and rollback records. Back up the affected databases and protected configuration. The standard smoke account files are currently absent. Obtain explicit approval for the manual bootstrap sequence and its temporary check limitations before changing any running service. Each host needs a distinct synthetic account and private smoke configuration.
2. Prepare the dedicated sandbox databases and roles, apply the reviewed migrations in order, and verify the private mail and Stripe relay boundaries. Keep checkout, registration, sign-in and mail disabled until their prerequisites pass. Use only test-mode Stripe keys and the Production test destination's signing secret. See [#542](https://github.com/ISYS3462-Squad10HN/customer/pull/542) for the Identity launcher check.
3. Deploy one Identity canary, then the second backend with mail disabled. Run the reviewed mail readiness check on each host. Verify the signed image and dependency health at each step.
4. Deploy Gateway and verify its trusted peers and signed-in routes. Enable only the synthetic Identity registration, sign-in and mail scope after the readiness checks pass. Activate the synthetic accounts through the isolated sinks. Verify local and public authenticated checks and install the private smoke configurations. Stop if the approved bootstrap sequence cannot establish both checks.
5. Deploy Commerce and Web in the reviewed order. Check exact image identity and dependencies after each step. Verify the exact webhook path rejects an invalid signature before enabling the Stripe test destination and checkout. Leave all other ingress and live payment processing unchanged.
6. Sign in through the portal, complete a Stripe test checkout and verify the signed callback, active membership and order state. Replay the same idempotency key and confirm one payment. Record sanitized test evidence on #508 and #207.

## Recovery

Stop the rollout on a failed gate. Disable checkout first and retain the signed callback handler, relay and payment records for reconciliation. Restore the recorded configuration and component digests in reverse order after reviewing the affected dependencies. Verify both authenticated checks after rollback. Preserve sandbox data and keep mail and registration disabled before stopping the isolated sinks.

This plan remains pending independent Production approval. Merging this document does not establish live acceptance.
