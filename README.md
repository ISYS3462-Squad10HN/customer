# RoomScanner — Customer Portal (CP)

Subsystem of the **RoomScanner** accommodation booking platform (squad org `ISYS3462-Group8HN`).
Course: EEET2582/ISYS3461 — System Architecture and Design.

- **Partner subsystem:** [`ISYS3462-Group8HN/provider`](https://github.com/ISYS3462-Group8HN/provider) (Provider Portal team)
- **Shared API contract:** [`ISYS3462-Group8HN/api-contract`](https://github.com/ISYS3462-Group8HN/api-contract) — separate squad repo per TW-S02/TW-S06
- **Backend architecture target:** Ultimo — microservices (BE-U01…U09): Kafka inter-service comms, database-per-service, account & review sharding, Redis, API Gateway, service discovery, rate limiting, circuit breakers, escrow payments
- **Frontend architecture target:** Ultimo — headless components (FE-U01/U02) on React; level is chosen independently from backend (§5 Common Requirements) — confirm final choice with the team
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
| _(full name)_ | [@ncpz](https://github.com/ncpz) | _(fill in)_ |
| _(full name)_ | [@minhngu82](https://github.com/minhngu82) | |
| _(full name)_ | [@Vinhle1710](https://github.com/Vinhle1710) | |
| _(full name)_ | [@Handsomeboy88888](https://github.com/Handsomeboy88888) | |
| _(full name)_ | [@Quang6574](https://github.com/Quang6574) | |
| _(full name)_ | [@mpe1903](https://github.com/mpe1903) | |
| _(full name)_ | [@s4045608](https://github.com/s4045608) | |
| _(full name)_ | _(@pending — org shows 9 seats)_ | |

Each member must produce recognizable deliverables or substantial feedback on **all** of: data model, system architecture, UX/UI design, technical report, and development (TW-S07).

## Workflow (Common Requirements §4)

Project Board stages: `Product Backlog → Sprint Backlog → In-Progress → Review → Staging → Deployment → Done`, plus `Documentation` as a records column.

- From Sprint Backlog onward, every task carries an **assignee, deadline, cost/effort estimate and a Definition-of-Done checklist** (TW-S03, TW-U01). Invalid Done tasks must stay < 10% (TW-U02).
- Review tasks get a **reviewer assigned alongside the owner**; feedback resolution is documented (TW-M02).
- **≥ 2 stand-ups per week**; each member's did / do / blocks; minutes on the board **within 24 h** (TW-S04).
- Use GitHub continuously for all deliverable versions — up to 10 pts penalty otherwise (P1).
- Task/stand-up templates: [.github/ISSUE_TEMPLATE](.github/ISSUE_TEMPLATE).

## Repository layout

```
customer/
├── README.md                  ← this file (name mapping, milestones, workflow)
├── docs/
│   ├── charter/               ← Project Charter (due BEFORE M1, P4)
│   ├── design/                ← design report, data model, C4 diagrams (M1)
│   ├── decisions/             ← architecture decision records
│   └── standups/              ← stand-up minutes copies (board upload is authoritative)
├── .github/
│   ├── ISSUE_TEMPLATE/        ← task template with DoD checklist; stand-up template
│   └── pull_request_template.md
└── (source arrives in Milestone 2 work — frontend/ and backend/ trees)
```

## Design deliverables for M1 (see docs/design/)

One backend container diagram, one frontend container diagram, **two backend component diagrams**, **two frontend component diagrams** (ARCH-D01…D06) + complete data model + six-quality-attribute justification (maintainability, extensibility, resilience, scalability, security, performance — 2 advantages and 2 limitations each, M1-P03).
