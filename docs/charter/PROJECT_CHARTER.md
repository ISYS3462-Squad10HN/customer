# Project Charter — Customer Portal Team

Team 19, Squad 10. The charter deadline is **4 December 2026, 18:00 ICT**.

## 1. Project summary
Team 19 delivers the RoomScanner Customer Portal for Squad 10. Customers can find accommodation, book and pay, review stays, and receive Premium regional-event notifications. Japan and South Korea are the M2 operating countries. Provider Portal owns listings and reservations. The shared PMS supports cross-squad discovery and booking under a separate agreement.

## 2. Team and roles
The [repository roster](../../README.md#team-members) identifies the five team members and their GitHub accounts. The table records each member's M1 responsibilities as assigned on the [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) on 29 November 2026.

| Member | GitHub | M1 owner of | M1 reviewer of |
|---|---|---|---|
| Ngo Huy Hai Nam | `ncpz` | CP contract (#1, with Vinh), responsive UX (#9), repository and board standards (#44), teamwork evidence (#12, with Phong) | Data models (#6), service boundaries (#5), backend C4 (#7), design report (#10), CP API mapping (#43) |
| Le Pham Gia Vinh | `Vinhle1710` | CP contract (#1, with Nam), service boundaries (#5), data models (#6), backend C4 (#7), frontend C4 (#8), design report (#10) | Repository and board standards (#44) |
| Tran Minh Phong | `mpe1903` | CP API mapping to the squad contract (#43), teamwork evidence (#12, with Nam) | CP contract (#1), roster (#3), data models (#6), backend C4 (#7), design report (#10) |
| Lê Khôi | `khoile4058565` | No M1 issue yet. Authored the responsive UX follow-up states ([PR #47](https://github.com/ISYS3462-Squad10HN/customer/pull/47)) | Frontend C4 (#8), responsive UX (#9) |
| Trần Quốc Hùng | `s4045608` | No M1 issue yet. Recorded the lecturer progress meeting reflection (#50) | The roster names him as data-model reviewer, but the board does not yet list him on #6 |

The owners of the charter (#2), interview traces (#11) and PMS contract (#31) are still to be agreed by the team.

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

## 5. Communication and workflow
- The [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) tracks work through Product Backlog, Sprint Backlog, In-Progress, Review, Staging, Deployment and Done. Documentation holds meeting records. M1 design work is exempt from Deployment.
- Task discipline: assignee + deadline + effort estimate + DoD checklist from Sprint Backlog onward (TW-S03/U01); reviewer alongside owner (TW-M02); invalid Done tasks < 10% (TW-U02).
- Stand-up minutes uploaded to the board within 24 h (TW-S04).
- Sprint retrospective/review at each sprint end (TW-S05); lecturer session the week before each milestone.
- Non-contributing members: re-task within 48 h, then escalate to Course Coordinator (TW-S07).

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
