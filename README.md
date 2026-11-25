# RoomScanner — Customer Portal (CP)

[![Project Board](https://img.shields.io/badge/Task_Board-CP_Board-181717?logo=github&style=flat)](https://github.com/orgs/ISYS3462-Group8HN/projects/4)
[![API Contract](https://img.shields.io/badge/Squad_Contract-api--contract-181717?logo=github&style=flat)](https://github.com/ISYS3462-Group8HN/api-contract)
[![Partner](https://img.shields.io/badge/Partner_Subsystem-provider-181717?logo=github&style=flat)](https://github.com/ISYS3462-Group8HN/provider)
[![Milestone 1](https://img.shields.io/badge/Milestone_1-2026--12--04-critical?style=flat)](https://github.com/ISYS3462-Group8HN/customer/milestone/1)
[![Milestone 2](https://img.shields.io/badge/Milestone_2-2027--01--13-informational?style=flat)](https://github.com/ISYS3462-Group8HN/customer/milestone/2)

Subsystem of the **RoomScanner** accommodation booking platform (squad org `ISYS3462-Group8HN`).
Course: EEET2582/ISYS3461 — System Architecture and Design.

- **Partner subsystem:** [`ISYS3462-Group8HN/provider`](https://github.com/ISYS3462-Group8HN/provider) (Provider Portal team)
- **Shared API contract:** [`ISYS3462-Group8HN/api-contract`](https://github.com/ISYS3462-Group8HN/api-contract) — separate squad repo per TW-S02/TW-S06
- **Backend architecture target:** Ultimo — microservices (BE-U01…U09): Kafka inter-service comms, database-per-service, account & review sharding, Redis, API Gateway, service discovery, rate limiting, circuit breakers, escrow payments
- **Frontend architecture target:** Ultimo — headless components (FE-U01/U02) on React (frontend level is selected independently from backend, §5 Common Requirements)
- **Integration transport:** Kafka request/response per INT-U01…U03 (correlated channels, resend on failure); Partner Adapter + mocks where PP implements a lower level (lecturer-approved)

## Milestones

| Milestone | Due 18:00 | Scope |
|---|---|---|
| API contract (squad repo) | **2026-11-20** | endpoint, protocol, JSON request/response structures + field types, **example JSON objects for every endpoint** (TW-S06, TW-M01, TW-U04) |
| Milestone 1 — design | **2026-12-04** | design report, complete data model, C4 diagram set (ARCH-D01…D06), Project Charter (TW-E04/P4), task records, stand-up minutes, contribution declaration |
| Milestone 2 — implementation | **2027-01-13** | deployed subsystem, demo, API contract, deployment evidence, contribution evidence, final ZIP **on GitHub** (TW-E03/P3) |

Deployment stage is exempt for Milestone 1 (Common Requirements §4.1).

## Team members — name ↔ GitHub username mapping (TW-E01)

> GitHub contribution evidence is collected from these usernames at submission (repos go public ≤ 24h before the deadline, TW-E02). If your username does not contain both your first and last name, your full name **must** be stated here.

| Full name | GitHub username | Primary role |
|---|---|---|
| Ngo Huy Hai Nam | [`ncpz`](https://github.com/ncpz) | Repository setup and CP contract co-owner |
| Le Pham Gia Vinh | [`Vinhle1710`](https://github.com/Vinhle1710) | M1 design draft and CP contract co-owner |
| Le Khoi | [`khoile4058565`](https://github.com/khoile4058565) | Confirm Canvas name and role |
| Tran Minh Phong | [`mpe1903`](https://github.com/mpe1903) | Reviewed and merged the CP contract baseline |
| Tran Quoc Hung | [`s4045608`](https://github.com/s4045608) | Confirm Canvas name and role |

The handles above match the five members of the ISYS3462-Group10HN GitHub organization. Each member confirms the spelling used on Canvas under [roster issue #3](https://github.com/ISYS3462-Group10HN/customer/issues/3).

Each member must produce recognizable deliverables or substantial feedback on **all** of: data model, system architecture, UX/UI design, technical report, and development (TW-S07).

## Workflow (Common Requirements §4)

Project Board stages: `Product Backlog → Sprint Backlog → In-Progress → Review → Staging → Deployment → Done`, plus `Documentation` as a records column.

- From Sprint Backlog onward, every task carries an **assignee, deadline, cost/effort estimate and a Definition-of-Done checklist** (TW-S03, TW-U01). Invalid Done tasks must stay < 10% (TW-U02).
- Review tasks get a **reviewer assigned alongside the owner**; feedback resolution is documented (TW-M02).
- **≥ 2 stand-ups per week**; each member's did / do / blocks; minutes on the board **within 24 h** (TW-S04).
- Use GitHub continuously for all deliverable versions — up to 10 pts penalty otherwise (P1).
- Task/stand-up templates: [.github/ISSUE_TEMPLATE](.github/ISSUE_TEMPLATE).

## Repository strategy

This repository holds the complete Customer Portal subsystem: one directory per microservice, one frontend, and shared deployment infrastructure (decision record: [ADR-001](docs/decisions/ADR-001-team-monorepo.md)). Each service directory is an independently deployable unit with its own Dockerfile, database connection string, and bounded context — satisfying BE-U01…U03 and DEP-M02 regardless of repository layout, which the Common Requirements leave to the team (TW-S02 requires only the org-level organization: `customer` + `provider` + `api-contract`).

## Repository layout

```
customer/
├── README.md                          ← subsystem overview, milestones, name mapping
├── CONTRIBUTING.md                    ← branch, commit, PR, task-lifecycle conventions
├── docs/
│   ├── charter/                       ← Project Charter (due before M1, P4)
│   ├── design/                        ← design report, data model, C4 diagrams (M1)
│   ├── decisions/                     ← architecture decision records (ADR)
│   └── standups/                      ← stand-up minute records (TW-S04)
├── services/                          ← backend microservices (BE-U01…U09), one folder each
│   ├── api-gateway/                   ← controlled entry point (BE-U05)
│   ├── service-discovery/             ← instance registry with credentials (BE-U06/U07)
│   ├── identity-service/              ← accounts, SSO, sessions, sharding (CP 2.1–2.3)
│   ├── booking-coordination-service/  ← search orchestration + booking requests (CP 2.4, 2.7)
│   ├── payment-service/               ← escrow + Premium membership (CP-MONEY-U01…U04, CP-SUB)
│   ├── review-service/                ← reviews, statistics, sharding (CP 2.6)
│   ├── event-service/                 ← events, favorites, notifications (CP 2.5)
│   └── partner-adapter/               ← PP/PMS integration + mocks (INT-U01…U03)
├── frontend/                          ← React application (FE-L01…L05, FE-U01/U02)
└── infra/                             ← Docker Compose, deployment configs (DEP-U01…U06)
```

## Design deliverables for M1 (see docs/design/)

One backend container diagram, one frontend container diagram, **two backend component diagrams**, **two frontend component diagrams** (ARCH-D01…D06) + complete data model + six-quality-attribute justification (maintainability, extensibility, resilience, scalability, security, performance — 2 advantages and 2 limitations each, M1-P03).
