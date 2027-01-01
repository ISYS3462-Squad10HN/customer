# Production Stripe sandbox rollout for #508

This is the proposed coordinated rollout for [#508](https://github.com/ISYS3462-Squad10HN/customer/issues/508) under [#207](https://github.com/ISYS3462-Squad10HN/customer/issues/207). It covers Premium checkout using Stripe test mode. Production PP and PMS booking connections remain outside this rollout.

The [sandbox runbook](../infra/production-cd/stripe-sandbox.md) and [Production bootstrap guide](../scripts/release/PRODUCTION-BOOTSTRAP.md) describe the host checks. Keep automatic delivery disabled. The operator needs independent approval of the exact releases, order, dependencies, smoke checks and rollback scope under #207 before making changes.

## Release scope

Identity, Commerce and Web identify commit `5534f2d67b9363a0433a7918e5c6b3e1f3207f0b`. Gateway identifies `fe8abbd6c4bb04d8063267ed1d66bdd8e2a389fb` and includes [#527](https://github.com/ISYS3462-Squad10HN/customer/pull/527). Each release is marked coordinated. Verify the release attestations and digests on the target hosts before use.

| Component | Candidate | Image digest |
| --- | --- | --- |
| Identity, both backends | [v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/releases/tag/identity-service/v0.1.0) | `sha256:3d20c006207c1ae3fa0d0f0189cb0ab6c6469aee840bed795a87e46c3e829ee8` |
| Commerce, backend A | [v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/releases/tag/commerce-service/v0.1.0) | `sha256:ae11c571a77a484791be5ae72e18fbc76070e844a1b5a58ce2034e16f309a4e8` |
| Gateway, infrastructure | [v0.2.0](https://github.com/ISYS3462-Squad10HN/customer/releases/tag/api-gateway/v0.2.0), [release run](https://github.com/ISYS3462-Squad10HN/customer/actions/runs/53160096192) | `sha256:1bd092fdb238d92aa63c863956da0ac06a4602af999521f19a844e63c712aa56` |
| Web | [v0.1.0](https://github.com/ISYS3462-Squad10HN/customer/releases/tag/web/v0.1.0) | `sha256:68ee6b06a59af3d0340eed95b853c5f7479e36adc51d4f04ede6e4f074a8567d` |

The current rollback records must be checked again immediately before rollout. Identity v0.0.2 on both backends uses `sha256:9254e56afa329b7d827b19180ed7b3c6c127b17d4f9066cd559aa52397d929ef`. Commerce v0.0.2 uses `sha256:c23677fe75ebddd8a7c6304581148f705399d40fe9153b0d3e05f1fed322a625`. Gateway v0.0.3 uses `sha256:a5a850af71075da272496fad748060440b29d0a8e191c7a88146c11ef104cdd2`. Web v0.0.2 uses `sha256:3fea36c528e75c2b9aa13ad535eca4d7ce88018db98447be40fdc7be00f5d9bf`.

## Preparation and order

1. Confirm the maintenance window and independently review the release records, host roles, dependency probes and rollback records. Back up the affected databases and protected configuration. The standard smoke account files are currently absent. Check whether the current baseline can sign in and read the synthetic account's profile locally and through public HTTPS. Record the status without credentials.
2. If either baseline check cannot run, use the [one-time manual bootstrap proposal](https://github.com/ISYS3462-Squad10HN/customer/issues/207#issuecomment-8244283518) as the basis for a separate approval. Rehearse the exact baseline and candidate configurations in isolation with synthetic accounts. The proposed initial checks cover the approved image, service and dependency readiness, and the existing public portal and gateway responses. On rollback, verify the restored digest, configuration and those same responses. Stop before the first replacement unless the #207 owner approves the exact sequence and checks. The exception ends when both authenticated checks can run.
3. Prepare the dedicated sandbox databases and roles, apply the reviewed migrations in order, and verify the private mail and Stripe relay boundaries. Keep checkout, registration, sign-in and mail disabled until their prerequisites pass. Use only test-mode Stripe keys and the Production test destination's signing secret. See [#542](https://github.com/ISYS3462-Squad10HN/customer/pull/542) for the Identity launcher check.
4. Deploy one Identity canary, then the second backend with mail disabled only under the approved bootstrap procedure. Run the reviewed mail readiness check on each host and verify the signed image and dependency health. Keep the rollback configurations and baseline smoke credentials available. If rollback cannot pass the approved checks, stop.
5. Deploy Gateway with the Identity profile still disabled. Verify trusted peers and request limits under [#84](https://github.com/ISYS3462-Squad10HN/customer/issues/84), including separate customers through shared ingress and the limits across replicas. The current counters are per process. Record the accepted scope before enabling the profile. Require the linked [#102](https://github.com/ISYS3462-Squad10HN/customer/issues/102), [#97](https://github.com/ISYS3462-Squad10HN/customer/issues/97) and [#110](https://github.com/ISYS3462-Squad10HN/customer/issues/110) acceptance gates to pass.
6. Enable only the synthetic Identity registration, sign-in and mail scope after the readiness checks pass. Activate the synthetic accounts through the isolated sinks. Before replacing Web, use the existing public Web release to verify sign-in, own-profile access and sign-out through public HTTPS, alongside each local check. Install the private smoke configurations and run the reviewed [public check](../scripts/release/production_public_smoke.py) from #499. Stop if either check fails or the public path cannot reach the approved sandbox identity.
7. Deploy Commerce and Web in the reviewed order. Check exact image identity and dependencies after each step. Verify the exact webhook path rejects an invalid signature before enabling the Stripe test destination and checkout. Leave all other ingress and live payment processing unchanged.
8. Sign in through the portal, complete a Stripe test checkout and verify the signed callback, active membership and order state. Replay the same idempotency key and confirm one payment. Record sanitized test evidence on #508 and #207.

## Recovery

Stop the rollout on a failed gate. Disable checkout first. Retain the same test account, database, signed callback handler and relay until all in-flight payments are reconciled. Do not restore Commerce or Gateway configuration that removes the callback path while any payment remains pending. Restore the recorded configuration and component digests in reverse order after reviewing the affected dependencies. Verify both authenticated checks after rollback using the approved baseline credentials and configuration. Preserve sandbox data and keep mail and registration disabled before stopping the isolated sinks.

This plan remains pending independent Production approval. Merging this document does not establish live acceptance.
