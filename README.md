# RoomScanner — Customer Portal (CP)

[![Project Board](https://img.shields.io/badge/Task_Board-CP_Board-181717?logo=github&style=flat)](https://github.com/orgs/ISYS3462-Group10HN/projects/4)
[![API Contract](https://img.shields.io/badge/Squad_Contract-api--contract-181717?logo=github&style=flat)](https://github.com/ISYS3462-Group10HN/api-contract)
[![Partner](https://img.shields.io/badge/Partner_Subsystem-provider-181717?logo=github&style=flat)](https://github.com/ISYS3462-Group10HN/provider)
[![Milestone 1](https://img.shields.io/badge/Milestone_1-2026--12--04-critical?style=flat)](https://github.com/ISYS3462-Group10HN/customer/milestone/1)
[![Milestone 2](https://img.shields.io/badge/Milestone_2-2027--01--13-informational?style=flat)](https://github.com/ISYS3462-Group10HN/customer/milestone/2)

Customer Portal subsystem of the **RoomScanner** accommodation booking platform. Team 19 is in Squad 10. The GitHub organisation is `ISYS3462-Group10HN`.
Course: EEET2582/ISYS3461 — System Architecture and Design.

- **Partner subsystem:** [`ISYS3462-Group10HN/provider`](https://github.com/ISYS3462-Group10HN/provider) (Provider Portal team)
- **Shared API contract:** [`ISYS3462-Group10HN/api-contract`](https://github.com/ISYS3462-Group10HN/api-contract) — separate squad repo per TW-S02/TW-S06. CP service mapping and contract gaps: [docs/api](docs/api/README.md)
- **Backend architecture target:** Ultimo microservices (BE-U01…U09) with Kafka, database per service, account and review sharding, Redis, API Gateway, service discovery, rate limiting and circuit breakers.
- **Frontend architecture target:** Ultimo — headless components (FE-U01/U02) on React (frontend level is selected independently from backend, §5 Common Requirements)
- **Integration target:** Kafka request/reply and retry for applicable Ultimo exchanges. Each team is assessed separately and selects its own stack and effort level. Customer Portal will use real Provider interfaces where they supply the needed behaviour and provide contract-compatible mocks for higher-tier gaps.

Squad 10 selected **Japan and South Korea** for Milestone 2. Customer Portal targets Ultimo. The payment design targets the escrow bonus. The team also plans to attempt two-month favourite notification timing and full-text search. See the [requirements coverage](docs/design/Requirements-Coverage.md).

## Milestones

| Milestone | Due 18:00 | Scope |
|---|---|---|
| API contract (squad repo) | **2026-11-20** | endpoint, protocol, JSON request/response structures + field types, **example JSON objects for every endpoint** (TW-S06, TW-M01, TW-U04) |
| Milestone 1 — design | **2026-12-04** | design report, complete data model, C4 diagram set (ARCH-D01…D06), Project Charter, task records, stand-up minutes, contribution declaration |
| Milestone 2 — implementation | **2027-01-13** | deployed subsystem, demo, API contract, deployment evidence, contribution evidence, final ZIP **on GitHub** (TW-E03/P3) |

Deployment stage is exempt for Milestone 1 (Common Requirements §4.1).

<a name="team-members"></a>

## Team members — name ↔ GitHub username mapping (TW-E01)

> GitHub contribution evidence is collected from these usernames at submission (repos go public ≤ 24h before the deadline, TW-E02). If your username does not contain both your first and last name, your full name **must** be stated here.

| Full name | GitHub username | Primary role |
|---|---|---|
| Ngo Huy Hai Nam | [`ncpz`](https://github.com/ncpz) | Repository setup and CP contract co-owner |
| Le Pham Gia Vinh | [`Vinhle1710`](https://github.com/Vinhle1710) | M1 design and CP contract co-owner |
| Lê Khôi | [`khoile4058565`](https://github.com/khoile4058565) | Roster documentation and assigned reviewer for frontend C4 and UX |
| Tran Minh Phong | [`mpe1903`](https://github.com/mpe1903) | API reference and CP contract review |
| Trần Quốc Hùng | [`s4045608`](https://github.com/s4045608) | Reviewer for the Customer Portal and squad data models |

The handles above match the five GitHub Team 19 members. Each member confirms the spelling used on Canvas under [roster issue #3](https://github.com/ISYS3462-Group10HN/customer/issues/3).

Each member must produce recognizable deliverables or substantial feedback on **all** of: data model, system architecture, UX/UI design, technical report, and development (TW-S07).

## Workflow (Common Requirements §4)

Project Board stages: `Product Backlog → Sprint Backlog → In-Progress → Review → Staging → Deployment → Done`, plus `Documentation` as a records column.

- From Sprint Backlog onward, every task carries an **assignee, deadline, cost/effort estimate and a Definition-of-Done checklist** (TW-S03, TW-U01). Invalid Done tasks must stay < 10% (TW-U02).
- Review tasks get a **reviewer assigned alongside the owner**; feedback resolution is documented (TW-M02).
- **≥ 2 stand-ups per week**; each member's did / do / blocks; minutes on the board **within 24 h** (TW-S04).
- Use GitHub continuously for all deliverable versions — up to 10 pts penalty otherwise (P1).
- Task/stand-up templates: [.github/ISSUE_TEMPLATE](.github/ISSUE_TEMPLATE).

## Repository strategy

The team uses a monorepo for independently deployable services, the web application and deployment infrastructure. The [repository ADR](docs/decisions/ADR-001-team-monorepo.md) and [service boundary ADR](docs/decisions/ADR-002-customer-service-boundaries.md) record the design.

## Planned Milestone 2 repository layout

The Milestone 1 design and evidence live under `docs/`. The [Milestone 2 bootstrap](https://github.com/ISYS3462-Group10HN/customer/pull/33) introduces the application and infrastructure layout below.

```
customer/
├── README.md                          ← subsystem overview, milestones, name mapping
├── CONTRIBUTING.md                    ← branch, commit, PR, task-lifecycle conventions
├── docs/
│   ├── charter/                       ← Project Charter (due with M1, TW-E04/P4)
│   ├── design/                        ← design report, data model, C4 diagrams (M1)
│   └── decisions/                     ← architecture decision records (ADR)
├── architecture/                      ← C4-to-code map: which folder implements each container
├── apps/web/                          ← React SPA (FE-L01…L05, FE-U01/U02)
├── services/                          ← business services (BE-U01…U03), one per ADR-002 boundary
│   ├── identity-service/              ← Identity and Profile: accounts, SSO, sessions, sharding
│   ├── discovery-service/             ← Discovery: search through PP and PMS
│   ├── commerce-service/              ← Commerce: checkout, payments, Premium
│   ├── event-service/                 ← Regional Engagement: events, favourites, suggestion policy
│   ├── notification-service/          ← Notification: inbox, SSE and email delivery scaffold
│   └── review-service/                ← Reviews: reviews, archive, statistics
├── infra/                             ← gateway, Eureka, Compose, data stores (DEP-U01…U06)
│   ├── api-gateway/                   ← controlled entry point (BE-U04…U08)
│   └── service-registry/              ← Eureka with credentials (BE-U06/U07)
├── scripts/                           ← CI routing and release
├── performance/                       ← k6 profiles
└── verification/                      ← evidence rules
```

Agents start at [AGENTS.md](AGENTS.md). C4 names and folder names differ; [architecture/CONTEXT.md](architecture/CONTEXT.md) maps them.

## Design deliverables for M1 (see docs/design/)

One backend container diagram, one frontend container diagram, **two backend component diagrams**, **two frontend component diagrams** (ARCH-D01…D06) + complete data model + six-quality-attribute justification (maintainability, extensibility, resilience, scalability, security, performance — 2 advantages and 2 limitations each, M1-P03).
