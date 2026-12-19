# RoomScanner Customer Portal agent entry

This repository contains the Customer Portal web app and independently deployable backend modules. Start with the [assignment-first workflow](docs/M2-Agent-Workflow.md). Before coding, check assignment requirements, current contracts and owner decisions, issues and tasks, responsibilities, links, board and labels in that order. Then read the nearest AGENTS.md and CONTEXT.md. Review the current head before requesting more feedback.

For browser changes use [Modern Web Guidance and Taste](docs/M2-Agent-Workflow.md#browser-and-design-review) as applicable. Follow the [web standard](docs/M2-Web-Standard.md) and [RoomScanner design guide](apps/web/src/shared/ui/README.md) even without local plugins.

| Task | Read first |
|---|---|
| Build, run, and verify the monorepo | [BOOTSTRAP.md](BOOTSTRAP.md) |
| Scope a change and identify its review gate | [CONTEXT.md](CONTEXT.md) |
| Find the folder for a C4 container or component, or review API boundaries and data ownership | [architecture/CONTEXT.md](architecture/CONTEXT.md) |
| Implement a Java service or migration | [services/CONTEXT.md](services/CONTEXT.md), then the service's AGENTS.md |
| Implement a React route, hook, or API client | [web instructions](apps/web/AGENTS.md) and [web context](apps/web/CONTEXT.md) |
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
