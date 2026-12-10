# RoomScanner Customer Portal agent entry

This repository contains the Customer Portal web app and independently deployable backend modules. Start with the working area for one task.

| Task | Read first |
|---|---|
| Build, run, and verify the monorepo | [BOOTSTRAP.md](BOOTSTRAP.md) |
| Scope a change and identify its review gate | [CONTEXT.md](CONTEXT.md) |
| Find the folder for a C4 container or component, or review API boundaries and data ownership | [architecture/CONTEXT.md](architecture/CONTEXT.md) |
| Implement a Java service or migration | [services/CONTEXT.md](services/CONTEXT.md), then the service's AGENTS.md |
| Implement a React route, hook, or API client | [apps/web/CONTEXT.md](apps/web/CONTEXT.md) |
| Change gateway, discovery, or local containers | [infra/CONTEXT.md](infra/CONTEXT.md) |
| Change PR checks | [scripts/ci/CONTEXT.md](scripts/ci/CONTEXT.md) |
| Release a component or configure the deployment target | [scripts/release/CONTEXT.md](scripts/release/CONTEXT.md) |
| Check CI evidence or acceptance criteria | [verification/CONTEXT.md](verification/CONTEXT.md) |

Open the selected module's CONTEXT for its inputs, ownership and acceptance check. Read only the contract operation and fixtures affected by the task.

For all agent work, follow [M2 agent workflow](docs/M2-Agent-Workflow.md) and [security boundaries](SECURITY.md). Use an issue-scoped branch or worktree and return the exact tests and gaps. For browser work, use the [web implementation checklist](docs/M2-Web-Standard.md). Do not install plugins, run outside the assigned scope, supply credentials, publish, approve, merge or deploy without explicit authorization.

## Code Review Rules

- Prioritize broken authorization, cross-service data access, changed wire contracts, data leaks and unsafe payment state transitions.
- Flag missing failure-case evidence when behavior changes. Report whether tests were fixture, local, staging or partner tests.
- Distinguish a demonstrated issue from a question. Do not claim a check passed unless it was run on the reviewed revision.
