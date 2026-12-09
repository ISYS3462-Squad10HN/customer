# M2 engineering standard — Customer Portal

This is the implementation companion to [Repository Standards](Repository-Standards.md), not a replacement for the [Common Requirements](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1) or the [M2 plan](https://github.com/ISYS3462-Squad10HN/customer/issues/13). If an agreed design and a ticket disagree, resolve the difference in the relevant issue, ADR or contract before coding. M1 evidence stays intact.

## One codebase, separate services

- Keep the web app in `apps/web`, the independently buildable Java services in `services`, and gateway, discovery and deployment configuration in `infra`. Within a service, group related use cases; keep transport, persistence and partner-specific mapping at the edges. Validate input at those boundaries. Business rules should be testable without HTTP, Kafka or PostgreSQL.
- Share versioned contracts, not another service’s source or persistence model. Each service owns its connection, data and versioned migrations. A change must work on both a fresh database and an upgrade from the previous schema; seed data is for local development and demos, not upgrades. Record compatibility and rollback implications before deploying.
- In React, colocate feature hooks, typed API calls, views and tests. Put genuinely reusable behavior in shared components. Implement the two reusable and two business headless cases tracked in [#115](https://github.com/ISYS3462-Squad10HN/customer/issues/115) and [#116](https://github.com/ISYS3462-Squad10HN/customer/issues/116). For changed flows, check loading, empty, error, keyboard/focus and mobile layout.
- Use the versions documented in the bootstrap, the npm lockfile and exact formatter configurations. Format changed code separately from behavioral edits. Strict typing and lint do not replace tests. A new teammate should be able to build and smoke-test the project using the [draft setup instructions in bootstrap PR #33](https://github.com/ISYS3462-Squad10HN/customer/pull/33) without agent plugins or personal credentials.

## Contracts, tests and review

- [#98](https://github.com/ISYS3462-Squad10HN/customer/issues/98) and [API Contract #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11) track the immutable OpenAPI, AsyncAPI and PMS inputs. Check examples against schemas. Review incompatible changes with the other owner before changing a consumer or a published interface. Mark proposals and mocks; neither is real-partner evidence.
- Use unit tests for decisions and edge cases, service integration tests for data/broker behavior, and a small number of browser tests for observable journeys. Start with search → quote → sandbox capture → pending → Provider outcome. Cover expiry, failed payment, duplicate delivery, late replies and unknown results where applicable. Keep fixture, local-stack, staging and deployed results separate. Coverage gates are team policy, not course requirements or a substitute for these cases.
- Use the existing PR template, a short-lived branch and regular merges. A reviewer must check the current revision, evidence and feedback resolution independently of the author. Use GitHub’s reviewer assignment and record the actual reviewer on the linked Project item. Keep the stable fast CI gate; use cross-service validation for changes that need it. Before making a check mandatory, demonstrate that it runs for the intended target and cannot block its own installation. Where GitHub rules are unavailable, use the same manual merge checklist.

## Companion standards

- Use the [web implementation checklist](M2-Web-Standard.md) for browser-facing work and the [security policy](../SECURITY.md) for verification at trust boundaries.
- Use the [agent-assisted coding workflow](M2-Agent-Workflow.md) for scoped branches, reproducible evidence and human review. No agent tools are required to build or test.

## Evidence for Done

1. **Issue:** one owner, requirement IDs, deadline, estimate, dependencies, and testable acceptance criteria. Update the milestone, labels and linked Project fields. Do not double-count a parent roll-up or a mirrored cross-repo issue.
2. **PR:** link the issue, exact check run and affected contract/schema version. Record independent review and feedback resolution. Use `Closes` only when the merge actually completes the issue; otherwise use `Related`.
3. **Staging and deployment:** record the commit or image digest, environment, exact scenario and result. Include actual partner proof for Ultimo integration where required. Link rollback or recovery results when applicable. Use synthetic inputs; do not include credentials, personal data or signed forms in public review artifacts or CI logs.
4. **Board:** show the stage supported by evidence, not the merge alone. [#81](https://github.com/ISYS3462-Squad10HN/customer/issues/81) owns the shared staging suite; [#75](https://github.com/ISYS3462-Squad10HN/customer/issues/75) and [#84](https://github.com/ISYS3462-Squad10HN/customer/issues/84) track the assessed deployment and recovery.

For [bootstrap #32](https://github.com/ISYS3462-Squad10HN/customer/issues/32), verify the supported runtimes, an independent clean clone, a local runtime smoke test and CI for the exact reviewed revision. The [formatter pilot #132](https://github.com/ISYS3462-Squad10HN/customer/pull/132) is a separate follow-up and does not block bootstrap. Verify its formatter checks independently before making them required in CI. Do not mark work Done merely because these standards are written.
