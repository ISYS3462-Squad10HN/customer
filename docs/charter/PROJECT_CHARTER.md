# Project Charter — Customer Portal Team

> **Due before Milestone 1 (2026-12-04 18:00).** Not submitting it is a 2-point penalty (P4, TW-E04/TW-S09).
> Fill every section; keep it in this folder and link it from the submission.

## 1. Project summary
RoomScanner Customer Portal: customers find accommodation providers, browse rooms, book and pay (Ultimo escrow), rate providers, and receive Premium regional-event notifications. Squad sub-region: **to be recorded** (assigned sub-region and two service countries, pending squad confirmation). Cross-ecosystem: shared PMS with a partnered squad (separate agreement).

## 2. Team and roles
| Full name | GitHub username | Role | Contribution areas (TW-S07) |
|---|---|---|---|
| | | | data model / architecture / UX-UI / report / FE-BE |

## 3. Architecture selection
Backend: **Ultimo microservices** (BE-U01…U09) — Kafka, database-per-service, sharding, Redis, API Gateway, service discovery, rate limiting, circuit breakers, escrow.
Frontend: **Ultimo headless components** (FE-U01/U02) on React (FE-L01…L05 layer rules apply).
Repository structure: single team repository with per-service separation — [ADR-001](../decisions/ADR-001-team-monorepo.md).
Integration: Kafka request/response (INT-U01…U03) via the partner adapter; lecturer-approved mocks for partner functionality outside PP's implemented scope, recorded in the API contract.

## 4. Milestones and schedule
| Date | Milestone / checkpoint |
|---|---|
| 2026-11-20 18:00 | API contract uploaded (squad repo, TW-S06) |
| weekly | ≥2 stand-ups; sprint reviews/retrospectives (TW-S04/S05) |
| 2026-12-04 18:00 | **Milestone 1** — design report, data model, C4 diagrams, charter, contribution declaration |
| week before each milestone | lecturer retrospective session |
| 2027-01-13 18:00 | **Milestone 2** — implementation + deployment + final ZIP on GitHub |

## 5. Communication and workflow
- Project Board stages: Product Backlog / Sprint Backlog / In-Progress / Review / Staging / Deployment / Done / Documentation.
- Task discipline: assignee + deadline + effort estimate + DoD checklist from Sprint Backlog onward (TW-S03/U01); reviewer alongside owner (TW-M02); invalid Done tasks < 10% (TW-U02).
- Stand-up minutes uploaded to the board within 24 h (TW-S04).
- Sprint retrospective/review at each sprint end (TW-S05); lecturer session the week before each milestone.
- Non-contributing members: re-task within 48 h, then escalate to Course Coordinator (TW-S07).

## 6. Quality attributes (M1-P03 targets)
Maintainability, extensibility, resilience, scalability, security, performance — the design must present 2 advantages and 2 limitations per quality with concrete RoomScanner examples.

## 7. Risks and mitigations
_(e.g., Kafka demo flakiness → contract tests against mock + real partner; escrow sandbox limits → verified test cards; shard-routing edge cases → integration tests; contribution imbalance → board visibility + 48h rule)_

## 8. Contribution declaration approach
Board activity + commit history feed the per-milestone contribution declaration (TW-S09); repos stay private until ≤24 h before submission, then public for the GitHub usage report (TW-E02).
