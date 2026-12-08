# Project Charter — Customer Portal Team

Team 19, Squad 10. The charter deadline is **4 December 2026, 18:00 ICT**.

The official Canvas form is [`Team19_Project_Charter.docx`](Team19_Project_Charter.docx). It carries the same content as this page, laid out in the template's fields. Member signatures go on the form itself.

## 1. Project summary
Team 19 delivers the RoomScanner Customer Portal for Squad 10. Customers can find accommodation, book and pay, review stays, and receive Premium regional-event notifications. Japan and South Korea are the M2 operating countries. Provider Portal owns listings and reservations. The shared PMS supports cross-squad discovery and booking under a separate agreement.

## 2. Team and roles
The [repository roster](../../README.md#team-members) identifies the five team members and their GitHub accounts. Vinh is the team representative. The table lists the M1 work each member owns or reviews on the team board as of 1 December 2026. The lecturer is Dat Trinh; Team 20 (Provider Portal) is the partner team.

| Member | GitHub | M1 responsibilities |
|---|---|---|
| Ngo Huy Hai Nam | `ncpz` | Repository and board standards (#44); CP contract co-owner (#1); PMS contract with the partner squad (#31); teamwork evidence and submission audit co-owner (#12) |
| Le Pham Gia Vinh | `Vinhle1710` | Team representative; service boundaries (#5); backend and frontend C4 views (#7, #8); design report co-owner (#10); CP contract co-owner (#1); teamwork evidence co-owner (#12); earlier data model and design drafts (PR #23) |
| Tran Minh Phong | `mpe1903` | CP API mapping to the squad contract (#43); this charter (#2); teamwork evidence co-owner (#12) |
| Le Khoi | `khoile4058565` | Responsive UX states (PR #47); M1 design evidence and interview walkthrough (PR #52, #11) |
| Tran Quoc Hung | `s4045608` | Customer Portal and squad data models (#6); design report co-owner (#10); independent reviewer of the M1 design (PR #42); lecturer progress meeting reflection (#50) |

Each member contributes recognisable work or substantive review to the data model, architecture, UX/UI, technical report and applicable development work (TW-S07). At sprint planning, the team agrees each member's tasks, time commitment and reviewer. Raise missed commitments at the stand-up and use the course's escalation procedure when needed.

## 3. Architecture selection
Backend target: **Ultimo microservices** (BE-U01…U09), with Kafka, database-per-service, sharding, Redis, a gateway, service discovery, rate limiting and circuit breakers.
Frontend: **Ultimo headless components** (FE-U01/U02) on React (FE-L01…L05 layer rules apply).
Repository structure: a team monorepo with independently deployable services. [ADR-001](../decisions/ADR-001-team-monorepo.md) covers repository organisation. [ADR-002](../decisions/ADR-002-customer-service-boundaries.md) records the proposed business boundaries for review.
Integration: Kafka request/reply (INT-U01…U03) for applicable exchanges. Each portal team selects its own stack and effort. CP targets maximum effort and will provide contract-compatible mock APIs for higher-tier functions PP cannot supply. The two squads agree their own PMS interfaces and adaptation plan separately.

## 4. Milestones and schedule
| Date | Milestone / checkpoint |
|---|---|
| 2026-11-20 18:00 | API contract deadline. The baseline [merged at 17:59 ICT](https://github.com/ISYS3462-Group10HN/api-contract/pull/1). |
| weekly | ≥2 stand-ups; sprint reviews/retrospectives (TW-S04/S05) |
| 2026-12-02 | Internal target for integrated report and contract review |
| 2026-12-04 18:00 | **Milestone 1** — design report, data model, C4 diagrams, charter, contribution declaration |
| week before each milestone | lecturer retrospective session |
| 2027-01-13 18:00 | **Milestone 2** — implementation + deployment + final ZIP on GitHub |

Sprint plan (Week 1 starts 26 October 2026):

| Sprint | Goals |
|---|---|
| Sprint 1 (W2–W3, 2–15 Nov) | Set up the board, repository, roster and squad channels. Draft the data model, system context and container-level architecture. |
| Sprint 2 (W4–W5, 16–29 Nov) | Merge the API contract baseline by 20 Nov. Agree the M1 design: C4 views, data models, service boundaries and responsive UX (PR #42, #47). Resolve review findings and record the PMS contract (#31). |
| Week 6 (30 Nov–4 Dec) | Freeze the report, data model and diagrams on 2 Dec. Verify against the requirements, collect signatures and the contribution declaration. Internal ZIP handoff on 3 Dec before 17:00 ICT; public release from 3 Dec 18:00 ICT; Canvas deadline 4 Dec 18:00 ICT. |
| Sprint 3 (W7–W8) | Bootstrap the monorepo and CI (#32). Identity and profile (#14). Search and room details (#15). |
| Sprint 4 (W9–W10) | Booking and sandbox payment with escrow. Reviews and rating statistics (#17). Premium membership and events (#16). |
| Final sprint (to 13 Jan 2027) | PP and PMS integration with labelled mocks. Deployment and end-to-end tests. Demo rehearsal and the M2 ZIP. |

## 5. Communication and workflow
- At least two online stand-ups per week (Did / Do / Blocks); daily progress updates in the team chat; decisions recorded on GitHub issues and PRs.
- Members reply to a team request within 24 hours on working days.
- Changes reach `main` only through a PR with one approving independent reviewer, using regular merges.
- The [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) tracks work through Product Backlog, Sprint Backlog, In-Progress, Review, Staging, Deployment and Done. Separate Project Documentation and Project Retrospective Meeting columns hold meeting minutes and sprint retrospective records. M1 design work is exempt from Deployment.
- Task discipline: assignee + deadline + effort estimate + DoD checklist from Sprint Backlog onward (TW-S03/U01); reviewer alongside owner (TW-M02); invalid Done tasks < 10% (TW-U02).
- Stand-up minutes uploaded to the board within 24 h (TW-S04).
- Sprint retrospective/review at each sprint end, filed in the Project Retrospective Meeting column (TW-S05); lecturer session the week before each milestone.
- Missed commitments: raise at the next stand-up and re-task with a small task due within 48 h, then escalate to the Course Coordinator (TW-S07).

## 6. Quality attributes (M1-P03 targets)
Maintainability, extensibility, resilience, scalability, security, performance — the design must present 2 advantages and 2 limitations per quality with concrete RoomScanner examples.

## 7. Risks and mitigations
| Risk | Mitigation |
|---|---|
| PP supports fewer exchanges at Ultimo | Record the real or mock path per operation in #1. Run both paths against the same applicable contract checks. |
| Payment succeeds while booking creation is uncertain | Persist the payment attempt and order ID, reconcile with PP, and test late replies before claiming successful recovery. |
| An account moves to a different shard | Verify the directory version and cache invalidation with email and phone login after migration. |
| The other squad cannot integrate in time | Agree the PMS contract under #31, then verify mock and real integration evidence separately. |
| Teamwork or design review evidence goes missing | Link the PR, reviewer feedback, issue and meeting record while work is in progress. |

## 8. Contribution declaration approach
The [evidence register](../design/M1-Submission-Readiness.md) links individual GitHub contributions that support the [official contribution declaration](https://rmit.instructure.com/courses/181252/files/56375699?wrap=1). Each member validates their contribution records. The project board holds the team's review and meeting records.

## Member approval

I approve the Team 19 charter at [revision `5e6b42f`](https://github.com/ISYS3462-Squad10HN/customer/blob/5e6b42f/docs/charter/PROJECT_CHARTER.md), including the official form [`Team19_Project_Charter.docx`](https://github.com/ISYS3462-Squad10HN/customer/blob/5e6b42f/docs/charter/Team19_Project_Charter.docx) at the same revision.

**Typed signature:** Tran Minh Phong (`mpe1903`) · 1 December 2026 (ICT)

I approve the Team 19 project charter at [revision `1979c47`](https://github.com/ISYS3462-Squad10HN/customer/blob/1979c47588911e14da5c017a62b734148f657909/docs/charter/PROJECT_CHARTER.md).

**Typed signature:** Le Pham Gia Vinh (`Vinhle1710`) · 1 December 2026 (ICT)

**Le Khoi** (`khoile4058565`) approved the charter at revision `dacd41c` in a [GitHub review](https://github.com/ISYS3462-Squad10HN/customer/pull/54#pullrequestreview-6132187713) · 1 December 2026 (ICT). The review asked for the lecturer's name, the updated roster and the separate Retrospective Meeting column, which were added in `5e6b42f`.

**Tran Quoc Hung** (`s4045608`) approved the charter at revision `dacd41c` in a [GitHub review](https://github.com/ISYS3462-Squad10HN/customer/pull/54#pullrequestreview-6132279155) · 1 December 2026 (ICT).

**Ngo Huy Hai Nam** (`ncpz`) approved the charter, including the internal ZIP handoff wording he requested, as confirmed to Phong · 1 December 2026 (ICT).

All five members have approved, and each has a typed signature on the official form. Final signatures and submission evidence are tracked in [#2](https://github.com/ISYS3462-Squad10HN/customer/issues/2).
