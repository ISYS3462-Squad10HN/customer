# Contributing — Customer Portal

Use the [repository and documentation standards](docs/Repository-Standards.md) and the [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) for the course workflow, evidence requirements and document review.

For implementation work, also follow the [M2 engineering standard](docs/M2-Engineering-Standard.md).

## Before coding

Use the [assignment-first workflow](docs/M2-Agent-Workflow.md) and [agent routing](AGENTS.md) for human and assisted changes. Start with the requirement, current operation and decision record. Confirm the owner and reviewer, then reconcile the issue links and board. For browser changes include the [web evidence](docs/M2-Agent-Workflow.md#browser-and-design-review). Keep reviewer requests separate from actual approvals.

## Task lifecycle (board ↔ code)

1. Tasks are created from the **Task** issue template — every task carries an assignee, deadline, effort estimate and Definition-of-Done checklist (TW-S03, TW-U01).
2. Work moves through the board stages `Sprint Backlog → In-Progress → Review → Staging → Deployment → Done`; backlog refinement happens in `Product Backlog`; records (stand-up minutes, contract tasks) live in `Documentation` (TW-S04).
3. Every review task has a named reviewer alongside the owner; how the owner addressed the feedback is documented on the task (TW-M02).
4. A task may only reach `Done` when all Definition-of-Done items are checked; invalid Done tasks must stay below 10% of all tasks completed in the milestone (TW-U02).

## Branches

| Branch | Purpose | Rules |
|---|---|---|
| `main` | Integration branch | Use regular merge commits after independent approval and passing `CI required`. |
| `feature/<issue-number>-<slug>` | Feature or task work | Rebase onto `main` before review |
| `fix/<issue-number>-<slug>` | Bug fixes | Same as feature branches |
| `docs/<slug>` | Report, diagrams, charter, contract documentation | Same as feature branches |

## Commits

Conventional Commits format: `type(scope): summary` — for example `feat(booking): submit booking request via Kafka`, `docs(design): add backend container diagram`. Scope names a service directory, `frontend`, `infra`, or a docs area. Reference the task issue number in the pull request, not in every commit.

## Pull requests

Use the repository pull-request template. A pull request states the task it supports, the requirement IDs it implements (SRS and Common Requirements IDs), the owner and the reviewer, and the checked Definition-of-Done items. Use `Related #123` for a partial change and make sure `Development` does not list an unfinished issue that the merge would auto-close. Use `Closes #123` only if the merge completes the issue’s checklist. Reviewer feedback and its resolution are recorded on the linked task (TW-M02).

## Service boundaries (BE-U01…U03)

- One directory under `services/` = one bounded context = one deployable container.
- Services never import code from sibling service directories; inter-service communication is Kafka (BE-U02) or, for the API gateway, routed REST (BE-U05).
- Each service owns its database(s) and connection string (BE-U03) — no cross-service database access.

## Security

Never commit credentials, `.env` files, tokens, or payment-gateway keys (see `.gitignore`). Configuration is injected per environment through `infra/` deployment files.

## Stand-ups

At least two per week; minutes use the **Stand-up record** issue template and are placed in the `Documentation` column within 24 hours of the meeting (TW-S04). The board item is the record; minutes are not filed as files in the repository.
