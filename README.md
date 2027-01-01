# RoomScanner: Customer Portal

[![Latest pull request CI](https://github.com/ISYS3462-Squad10HN/customer/actions/workflows/ci.yml/badge.svg?event=pull_request)](https://github.com/ISYS3462-Squad10HN/customer/actions/workflows/ci.yml)
[![Latest pull request documentation link check](https://github.com/ISYS3462-Squad10HN/customer/actions/workflows/documentation.yml/badge.svg?event=pull_request)](https://github.com/ISYS3462-Squad10HN/customer/actions/workflows/documentation.yml)

Team 19 builds the Customer Portal for Squad 10 (Hanoi), working with the [Provider Portal](https://github.com/ISYS3462-Squad10HN/provider) and [shared squad API contract](https://github.com/ISYS3462-Squad10HN/api-contract). The M2 target is Ultimo. Squad 10 owns the Japan and South Korea markets, with Tokyo and Seoul as the initial demo cities. The portal can also show registered listings from partner squads through PMS.

**Start here:** [Run locally](BOOTSTRAP.md) · [Stage Board](https://github.com/orgs/ISYS3462-Squad10HN/projects/4/views/1) · [M2 plan](https://github.com/ISYS3462-Squad10HN/customer/issues/13) · [Contributing](CONTRIBUTING.md) · [M2 architecture](docs/design/M2-C4-Views.md)

The badges report the latest PR workflow results, not deployment status or proof that all services ran. The CI planner selects the components affected by each change.

## Run and verify

Use JDK 25 (LTS), Maven 3.9+, Node 26 and npm for local checks. The [bootstrap guide](BOOTSTRAP.md) has the Compose setup (Docker Engine 28.1+, Compose 2.36+), local ports, data boundaries and commands. The Compose web entry point is `http://localhost:3000`. This is a development stack, not a live booking demo.

## Service readiness

Snapshot of what is on `main` on **9 Dec 2026**. The issues linked below own live status and acceptance evidence. A bootable service or fixture test does not imply feature, partner, staging or deployment acceptance.

| Component | Verified baseline on `main` | Next evidence |
|---|---|---|
| [Web](apps/web/CONTEXT.md) | React/Vite shell and shared dialog/selection primitives; example checks in [#136](https://github.com/ISYS3462-Squad10HN/customer/pull/136). | Wire real Search and Trips screens; check keyboard and mobile behavior ([#115](https://github.com/ISYS3462-Squad10HN/customer/issues/115), [#116](https://github.com/ISYS3462-Squad10HN/customer/issues/116)). |
| [Identity & Profile](services/identity-service/CONTEXT.md) | Bootable scaffold and local service data setup. | Registration/activation, login/session, profile and shard recovery ([#14](https://github.com/ISYS3462-Squad10HN/customer/issues/14), [#95](https://github.com/ISYS3462-Squad10HN/customer/issues/95)). |
| [Discovery](services/discovery-service/CONTEXT.md) | Bootable scaffold. The fixture search slice is still a [draft](https://github.com/ISYS3462-Squad10HN/customer/pull/135). | Exact filtering and pagination ([#91](https://github.com/ISYS3462-Squad10HN/customer/issues/91)); live Provider contract confirmation ([API #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11)). |
| [Commerce](services/commerce-service/CONTEXT.md) | Bootable scaffold; no end-to-end booking or payment flow claimed. | Quote, sandbox capture, booking outcome and recovery ([#83](https://github.com/ISYS3462-Squad10HN/customer/issues/83), [#96](https://github.com/ISYS3462-Squad10HN/customer/issues/96), [#93](https://github.com/ISYS3462-Squad10HN/customer/issues/93)). |
| [Regional Engagement](services/event-service/CONTEXT.md) | Bootable scaffold; events and suggestion changes are not yet on `main`. | Admin event lifecycle, favourites, entitlement and live suggestions ([#16](https://github.com/ISYS3462-Squad10HN/customer/issues/16), [#109](https://github.com/ISYS3462-Squad10HN/customer/issues/109)). |
| [Notification](services/notification-service/CONTEXT.md) | Private scaffold with separate data and broker setup. Public inbox/SSE routes and SMTP delivery are not enabled. | Wire activation delivery and customer suggestions ([#18](https://github.com/ISYS3462-Squad10HN/customer/issues/18), [#111](https://github.com/ISYS3462-Squad10HN/customer/issues/111)). |
| [Reviews](services/review-service/CONTEXT.md) | Domain rules, booking eligibility and rating calculations merged; hosted Reviews Maven verification passed on [#137](https://github.com/ISYS3462-Squad10HN/customer/pull/137). | Persistence and concurrent eligibility checks, plus a verified Kafka ratings response ([#100](https://github.com/ISYS3462-Squad10HN/customer/issues/100), [#107](https://github.com/ISYS3462-Squad10HN/customer/issues/107)). |
| [Gateway, Eureka and data infrastructure](infra/CONTEXT.md) | Local fresh-clone smoke verified web, gateway, registry and data boundaries at [#33](https://github.com/ISYS3462-Squad10HN/customer/pull/33). | Deploy the agreed topology and verify routing, broker security and recovery on the target environment ([#75](https://github.com/ISYS3462-Squad10HN/customer/issues/75), [#84](https://github.com/ISYS3462-Squad10HN/customer/issues/84)). |

## Milestone 2 delivery

- **20 Dec:** Team 19’s internal fixture demo: search → quote → sandbox payment → pending → simulated Provider outcome in Trips. Label simulated steps as fixtures.
- **23 Dec:** Internal target for typed API examples and partner review in the [versioned squad contract](https://github.com/ISYS3462-Squad10HN/api-contract/blob/main/M2-Contract-Baseline.md). See [API #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11) for live contract tracking. The Dec 23 target is not the official final deadline.
- **13 Jan 2027, 18:00 Hanoi time:** one squad ZIP on Canvas. Include both teams’ source and seed data, contribution statistics and declarations. See [#87](https://github.com/ISYS3462-Squad10HN/customer/issues/87) for the representative, independent verification, GitHub evidence and receipt. The internal ZIP check is Jan 12.

Live partner integration, [staging and seeded verification](https://github.com/ISYS3462-Squad10HN/customer/issues/81), [deployment acceptance](https://github.com/ISYS3462-Squad10HN/customer/issues/84) and [team evidence](https://github.com/ISYS3462-Squad10HN/customer/issues/106) are still open. See the [Canvas M2 brief](https://rmit.instructure.com/courses/181252/assignments/1300957) and [requirements coverage](docs/design/Requirements-Coverage.md).

<a name="team-members"></a>

## Team and M2 ownership

> This name-to-GitHub mapping supports TW-E01 contribution evidence. See the course instructions for marking access and the publication window.

| Full name | GitHub username | Primary role |
|---|---|---|
| Ngo Huy Hai Nam | [`ncpz`](https://github.com/ncpz) | Discovery, PMS/partner contract coordination and GitHub resources |
| Le Pham Gia Vinh | [`Vinhle1710`](https://github.com/Vinhle1710) | Team lead; Commerce, shared backend setup and release |
| Lê Khôi | [`khoile4058565`](https://github.com/khoile4058565) | Regional Engagement, Premium frontend and shared UI |
| Tran Minh Phong | [`mpe1903`](https://github.com/mpe1903) | Identity and Profile; teamwork evidence |
| Trần Quốc Hùng | [`s4045608`](https://github.com/s4045608) | Trips, Reviews and integration QA; independent ZIP verification |

The handles above match the five GitHub Team 19 members. Each member confirms the spelling used on Canvas under [roster issue #3](https://github.com/ISYS3462-Squad10HN/customer/issues/3).

Service ownership does not replace individual contribution evidence across the assessed areas (TW-S07).

## Working agreements

Use the [repository standards](docs/Repository-Standards.md), [M2 engineering guide](docs/M2-Engineering-Standard.md) and [architecture-to-code map](architecture/CONTEXT.md). The task issue owns the acceptance checklist; the board tracks the workflow stage and the PR records review and checks. Keep partial PRs related without auto-closing their parent issues. File two stand-ups weekly in Documentation within 24 hours and record the sprint review and retrospective separately. Each component release is recorded on its release page and summarised in the [changelog](CHANGELOG.md).

The [M1 design and evidence](docs/design/README.md) remain the historical baseline. Use the [M2 views](docs/design/M2-C4-Views.md) for the current scaffold. Agent-assisted work starts at [AGENTS.md](AGENTS.md).
