# Team 19 Milestone 1 evidence

Milestone 1 and the Project Charter are due **4 December 2026 at 18:00 ICT**. [Canvas assessment](https://rmit.instructure.com/courses/181252/assignments/1300956) · [Common Requirements v1.1 amendment](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1)

| Deliverable | Evidence |
|---|---|
| Customer Portal architecture and design | [Design report](Design-Report.md), [C4 views](C4-Views.md), [CP data model](Customer-Data-Model.md), [requirements coverage](Requirements-Coverage.md) |
| UX and interview | [Wireframes](UX-Wireframes.md), [interview walkthrough](Interview-Walkthrough.md) |
| Charter and contribution declaration | [Team charter](../charter/PROJECT_CHARTER.md), [Canvas charter form](https://rmit.instructure.com/courses/181252/files/56376129?wrap=1), [Canvas declaration form](https://rmit.instructure.com/courses/181252/files/56375699?wrap=1) |
| Squad integration | [Logical data model](Squad-Data-Model.md), [CP–PP contract baseline](https://github.com/ISYS3462-Group10HN/api-contract/pull/1), [PMS coordination record](https://github.com/ISYS3462-Group10HN/customer/issues/31) |
| Teamwork | [Meeting evidence and open TW-S04 checks](../Meeting%20Minute/README.md) · [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) |

## GitHub contribution evidence

| Account | Recorded work |
|---|---|
| `ncpz` | [Repository setup](https://github.com/ISYS3462-Group10HN/customer/commit/7b091e2), [monorepo ADR](https://github.com/ISYS3462-Group10HN/customer/commit/2d8f4f2), [requirements review](https://github.com/ISYS3462-Group10HN/customer/commit/cabddff) |
| `Vinhle1710` | [CP API and C4 baseline](https://github.com/ISYS3462-Group10HN/api-contract/pull/1), [M1 design alignment](https://github.com/ISYS3462-Group10HN/customer/pull/42) |
| `mpe1903` | [Contract review and merge](https://github.com/ISYS3462-Group10HN/api-contract/pull/1), [API reference](https://github.com/ISYS3462-Group10HN/customer/pull/37) |
| Lê Khôi (`khoile4058565`) | [Corrected his roster entry](https://github.com/ISYS3462-Group10HN/customer/commit/4a35442bc2550d425ff3605bd2fae16dac9ee400) and [added Trần Minh Phong's full name](https://github.com/ISYS3462-Group10HN/customer/commit/8a130409e426fd23f7f648f73a2690ea2f706330) in [the original design PR](https://github.com/ISYS3462-Group10HN/customer/pull/23). |
| Trần Quốc Hùng (`s4045608`) | [Added his full name to the roster](https://github.com/ISYS3462-Group10HN/customer/commit/73858e4e4b1c45e422866f8e59463d7b156331ba) in [the original design PR](https://github.com/ISYS3462-Group10HN/customer/pull/23). |

## Board audit · 29 November 2026 snapshot

This is a **dated snapshot** of the [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) as recorded on 29 November 2026, for issue #12 (TW-S03, TW-U01, TW-U02 and TW-M02).

**Scope.** Customer Portal issues only (14 items). The tracker in [#12](https://github.com/ISYS3462-Squad10HN/customer/issues/12) counts seven Done tasks including [api-contract #4](https://github.com/ISYS3462-Squad10HN/api-contract/pull/4); that cross-repository item is not counted here. API Contract and Provider Portal items belong in the squad-level TW-S03 tally, not this one.

**"DoD ticked" is a count of ticks on the issue, not a verification.** It records how many Definition-of-Done checkboxes the owner had ticked on 29 Nov. Verified evidence is the linked PR, commit or document; see the per-issue trail on the board.

| Item | Status | Owner | Reviewer | Estimate | Deadline | DoD ticked | Finding (29 Nov) |
|---|---|---|---|---|---|---|---|
| #1 CP contract | In Progress | `ncpz`, `Vinhle1710` | `mpe1903` | 5 | 02/12 | 5/12 | OK |
| #2 Project Charter | Todo | — | — | 3 | 03/12 | 2/6 | **No owner or reviewer.** Minute #6 names Phong for the template transfer; still open (see follow-ups below). |
| #3 Roster | Done | `ncpz` | `mpe1903` | 1 | 28/11 | 3/3 | Valid Done (DoD ticks match the merged roster entries). |
| #5 Service boundaries | In Progress | `Vinhle1710` | `ncpz`, `mpe1903` | 3 | 28/11 | 3/5 | **Overdue** since 28/11. Agree a new date. |
| #6 Data models | In Progress | `Vinhle1710` | `ncpz`, `mpe1903` | 5 | 27/11 | 1/6 | **Overdue.** Agree a new date. |
| #7 Backend C4 | Done | `Vinhle1710` | `ncpz`, `mpe1903` | 3 | 27/11 | 4/4 | Valid Done (DoD ticks match the merged C4 views). |
| #8 Frontend C4 | Done | `Vinhle1710` | `khoile4058565` | 3 | 27/11 | 4/4 | Valid Done (DoD ticks match the merged C4 views). |
| #9 Responsive UX | Done | `ncpz` | `khoile4058565` | 3 | 27/11 | 4/4 | Valid Done (DoD ticks match the merged UX states). |
| #10 Design report | In Progress | `Vinhle1710` | `ncpz`, `mpe1903` | 5 | 02/12 | 0/7 | OK |
| #11 Interview traces | Todo | — | — | 3 | 03/12 | 0/5 | **No owner or reviewer.** Minute #6 names Khôi for the rehearsal; still open (see follow-ups below). |
| #12 Teamwork evidence | In Progress | `ncpz`, `mpe1903` | `mpe1903` | 3 | 04/12 | see issue | **Independent reviewer still open.** The named reviewer is also an owner; a reviewer who is not an owner is still needed. |
| #31 PMS contract | Todo | — | — | 3 | 02/12 | 0/6 | **No owner or reviewer.** Still open (see follow-ups below). |
| #43 CP API mapping | Done | `mpe1903` | `ncpz` | 2 | 02/12 | 11/11 | Valid Done (DoD ticks match [PR #37](https://github.com/ISYS3462-Squad10HN/customer/pull/37)). |
| #44 Repository standards | Done | `ncpz` | `mpe1903`, `Vinhle1710` | 2 | 02/12 | 5/5 | Valid Done (DoD ticks match [PR #45](https://github.com/ISYS3462-Squad10HN/customer/pull/45)). |

**Snapshot result (29 Nov):** 6 of 6 Done Customer Portal issues have a complete DoD tick count, so the invalid Done rate is 0% on this scope (TW-U02 target is under 10%). Three issues with deadlines (#2, #11 and #31) have no assignee or reviewer, which breaks TW-S03 and TW-M02. #5 and #6 are past their deadlines, and #12 has no independent reviewer.

Vinh owns or co-owns 6 of the 14 M1 issues, and Hùng and Khôi do not own an M1 issue on the board. Under TW-S07, the owners of #2, #11 and #31 should be spread across the team.

### Follow-ups since 29 November

- **#2 Project Charter.** Owner and reviewer still unset on the board. Phong is named in Minute #6 for the template transfer; that is a stand-up action, not an assignment. A team decision is still needed before 02/12.
- **#31 PMS contract.** Owner and reviewer still unset on the board. The first partner-squad reply arrived on 29 Nov; that unblocks engagement but does not assign ownership.
- **#12 Teamwork evidence.** Independent reviewer still open; the current reviewer is also an owner.
- **Independently reviewed merge of [#52](https://github.com/ISYS3462-Squad10HN/customer/pull/52).** On 30 November, Khôi's M1 design evidence and interview walkthrough was merged by `ncpz` with approving reviews from `s4045608` and `ncpz` — the only PR since the 29 Nov snapshot. It meets TW-M02 as a currently-reviewed merge and should be listed as such in the next snapshot.

## Independent review check · 29 November 2026 snapshot

TW-M02 and the [repository standards](../Repository-Standards.md) require a teammate's approving review before a pull request merges. This is a **dated snapshot** of every Team 19 merge up to 29 November 2026 (PR #52 merged on 30 November is listed under the board follow-ups and will appear in the next snapshot).

The five merges without a pre-merge approval already happened; the aim here is a dated record, not a backfilled approval. Where a teammate has since looked at the merged content, that is a **later verification note** — it is not treated as an approval before merge.

| Pull request | Author | Merged by | Approved before merge | Finding (29 Nov snapshot) |
|---|---|---|---|---|
| [customer #23](https://github.com/ISYS3462-Squad10HN/customer/pull/23) | `Vinhle1710` | `mpe1903` | `mpe1903` | Approved before merge. Reverted in #35. |
| [customer #35](https://github.com/ISYS3462-Squad10HN/customer/pull/35) | `mpe1903` | `mpe1903` | — | No pre-merge approval. Mechanical revert of #23; a later verification note by a teammate would close this entry. |
| [customer #36](https://github.com/ISYS3462-Squad10HN/customer/pull/36) | `mpe1903` | `mpe1903` | — | No pre-merge approval. Re-land of the content already approved in #23; a later verification note by a teammate would close this entry. |
| [customer #37](https://github.com/ISYS3462-Squad10HN/customer/pull/37) | `mpe1903` | `ncpz` | `ncpz` | Approved before merge. |
| [customer #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42) | `Vinhle1710` | `ncpz` | `s4045608`, `ncpz`, `khoile4058565`, `mpe1903` | Approved before merge. |
| [customer #45](https://github.com/ISYS3462-Squad10HN/customer/pull/45) | `ncpz` | `ncpz` | `Vinhle1710`, `mpe1903` | Approved before merge. |
| [customer #47](https://github.com/ISYS3462-Squad10HN/customer/pull/47) | `khoile4058565` | `khoile4058565` | `mpe1903` | Approved before merge. |
| [customer #48](https://github.com/ISYS3462-Squad10HN/customer/pull/48) | `mpe1903` | `mpe1903` | — | No pre-merge approval. Meeting minutes record only; a later verification note by a teammate would close this entry. |
| [customer #49](https://github.com/ISYS3462-Squad10HN/customer/pull/49) | `mpe1903` | `mpe1903` | — | No pre-merge approval. Meeting minutes record only; a later verification note by a teammate would close this entry. |
| [customer #51](https://github.com/ISYS3462-Squad10HN/customer/pull/51) | `khoile4058565` | `s4045608` | `s4045608` | Approved before merge. |
| [api-contract #1](https://github.com/ISYS3462-Squad10HN/api-contract/pull/1) | `Vinhle1710` | `mpe1903` | — (review-comment left pre-merge, not a formal approval) | No pre-merge approval. A later verification note by a teammate would close this entry. |
| [api-contract #5](https://github.com/ISYS3462-Squad10HN/api-contract/pull/5) | `Vinhle1710` | `ncpz` | `ncpz` | Approved before merge. |

**Snapshot result (29 Nov):** 7 of 12 merges up to 29 Nov have an approving review from a teammate before merge. Five do not — #35, #36, #48 and #49 in `customer`, and #1 in `api-contract` — and are kept as a dated record. For TW-M02, future merges should keep to the pre-merge approval rule; we do not retroactively relabel these five.

**Note.** `api-contract #7` was merged without review by `Quang6574`, who is not in Team 19, and is outside the Team 19 tally. Raise it with the Provider Portal team through the api-contract tracker.
