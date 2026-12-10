# Team 19 Milestone 1 evidence

Milestone 1 and the Project Charter are due **4 December 2026 at 18:00 ICT**. [Canvas assessment](https://rmit.instructure.com/courses/181252/assignments/1300956) · [Common Requirements v1.1 amendment](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1)

| Deliverable | Evidence |
|---|---|
| Customer Portal architecture and design | [Design report](Design-Report.md), [C4 views](C4-Views.md), [CP data model](Customer-Data-Model.md), [requirements coverage](Requirements-Coverage.md) |
| UX and interview | [Wireframes](UX-Wireframes.md), [interview walkthrough](Interview-Walkthrough.md) |
| Charter and contribution declaration | [Team charter](../charter/PROJECT_CHARTER.md), [Canvas charter form](https://rmit.instructure.com/courses/181252/files/56376129?wrap=1), [Canvas declaration form](https://rmit.instructure.com/courses/181252/files/56375699?wrap=1) |
| Squad integration | [Logical data model](Squad-Data-Model.md), [CP–PP contract baseline](https://github.com/ISYS3462-Group10HN/api-contract/pull/1), [PMS coordination record](https://github.com/ISYS3462-Group10HN/customer/issues/31) |
| Teamwork | [Stand-up records #61–#66](https://github.com/ISYS3462-Squad10HN/customer/issues?q=label%3Astandup) (Project **Documentation**) · [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) |

## GitHub contribution evidence

This index lists GitHub evidence from 20 November to 4 December 2026 at 18:00 ICT. Counts cover each member’s authored PRs merged into `main`, checked against GitHub. Reviews, issues and cross-squad contributions are separate evidence. Phong’s Customer count includes the M1 design revert and re-land.

| Member | GitHub | Customer PRs | API Contract PRs | Authored example | Peer review example |
|---|---|---:|---:|---|---|
| Ngo Huy Hai Nam | `ncpz` | 5 | 1 | [Aligned the shared data model with the PMS proposal](https://github.com/ISYS3462-Squad10HN/customer/pull/73) | [Checked data ownership and checkout/refund flows](https://github.com/ISYS3462-Squad10HN/customer/pull/42#pullrequestreview-6068922117) |
| Le Pham Gia Vinh | `Vinhle1710` | 10 | 6 | [Defined checkout quotes, price acceptance and booking recovery](https://github.com/ISYS3462-Squad10HN/api-contract/pull/10) | [Checked late outcome replay and local booking states](https://github.com/ISYS3462-Squad10HN/customer/pull/67#pullrequestreview-6133803548) |
| Tran Minh Phong | `mpe1903` | 7 | 0 | [Mapped 40 REST operations and 10 Kafka exchanges to five services](https://github.com/ISYS3462-Squad10HN/customer/pull/37) | [Flagged the missing checkout quote currency](https://github.com/ISYS3462-Squad10HN/customer/pull/47#discussion_r4716513774) |
| Lê Khôi | `khoile4058565` | 4 | 0 | [Linked feature flows to data records and wrote the walkthrough](https://github.com/ISYS3462-Squad10HN/customer/pull/52) | [Flagged missing Provider Portal links in two C4 diagrams](https://github.com/ISYS3462-Squad10HN/customer/pull/60#pullrequestreview-6133703559) |
| Trần Quốc Hùng | `s4045608` | 3 | 0 | [Updated C4 diagrams for local Kafka and proposed PMS routes](https://github.com/ISYS3462-Squad10HN/customer/pull/69) | [Checked Hanoi booking recovery and outcome replay](https://github.com/ISYS3462-Squad10HN/customer/pull/67#pullrequestreview-6133833480) |

This index is not the contribution declaration. The submitted declaration went through the private Canvas handoff and is not included in this change. [Customer #12](https://github.com/ISYS3462-Squad10HN/customer/issues/12) tracks verification of the exact copy in the final ZIP.

### Phong’s substantive reviews

| Area | Evidence |
|---|---|
| Data stores | [Discovery stores and session Redis failure behaviour](https://github.com/ISYS3462-Squad10HN/customer/pull/42#pullrequestreview-6069015555) |
| Architecture | [Commerce writes around Stripe and recovery after a lost reply](https://github.com/ISYS3462-Squad10HN/customer/pull/57#pullrequestreview-6133536474) |
| Ratings | [Unavailable shard returns a retryable error instead of zero reviews](https://github.com/ISYS3462-Squad10HN/customer/pull/59#pullrequestreview-6133538027) |
| Cancellation | [Cancel-before-create contract gap and corrected fixture](https://github.com/ISYS3462-Squad10HN/api-contract/pull/6#pullrequestreview-6133538786) |
| Checkout | [Missing quote currency feedback](https://github.com/ISYS3462-Squad10HN/customer/pull/47#discussion_r4716513774) and [typed USD/KRW quotes](https://github.com/ISYS3462-Squad10HN/api-contract/pull/10) |
| Technical report | [Independent review of the PMS route and pending outcomes](https://github.com/ISYS3462-Squad10HN/customer/pull/68#pullrequestreview-6148859872) |

## Board audit · 29 November 2026 snapshot

This is a **dated snapshot** of the [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) as recorded on 29 November 2026, for issue #12 (TW-S03, TW-U01, TW-U02 and TW-M02).

**Scope.** Customer Portal issues only (14 items). The tracker in [#12](https://github.com/ISYS3462-Squad10HN/customer/issues/12) counts seven Done tasks including [api-contract #4](https://github.com/ISYS3462-Squad10HN/api-contract/issues/4); that cross-repository item is not counted here. API Contract and Provider Portal items belong in the squad-level TW-S03 tally, not this one.

**"DoD ticked" is a count of ticks on the issue, not a verification.** It records how many Definition-of-Done checkboxes the owner had ticked on 29 Nov. Verified evidence is the linked PR, commit or document; see the Done-row verification table below.

| Item | Status | Owner | Reviewer | Estimate | Deadline | DoD ticked | Finding (29 Nov) |
|---|---|---|---|---|---|---|---|
| #1 CP contract | In Progress | `ncpz`, `Vinhle1710` | `mpe1903` | 5 | 02/12 | 5/12 | OK |
| #2 Project Charter | Todo | — | — | 3 | 03/12 | 2/6 | **No owner or reviewer.** [Minute #6](https://github.com/ISYS3462-Squad10HN/customer/issues/66) names Phong for the template transfer; still open (see follow-ups below). |
| #3 Roster | Done | `ncpz` | `mpe1903` | 1 | 28/11 | 3/3 | Done; see Done-row verification below. |
| #5 Service boundaries | In Progress | `Vinhle1710` | `ncpz`, `mpe1903` | 3 | 28/11 | 3/5 | **Overdue** since 28/11. Agree a new date. |
| #6 Data models | In Progress | `Vinhle1710` | `ncpz`, `mpe1903` | 5 | 27/11 | 1/6 | **Overdue.** Agree a new date. |
| #7 Backend C4 | Done | `Vinhle1710` | `ncpz`, `mpe1903` | 3 | 27/11 | 4/4 | Done; see Done-row verification below. |
| #8 Frontend C4 | Done | `Vinhle1710` | `khoile4058565` | 3 | 27/11 | 4/4 | Done; see Done-row verification below. |
| #9 Responsive UX | Done | `ncpz` | `khoile4058565` | 3 | 27/11 | 4/4 | Done; see Done-row verification below. |
| #10 Design report | In Progress | `Vinhle1710` | `ncpz`, `mpe1903` | 5 | 02/12 | 0/7 | OK |
| #11 Interview traces | Todo | — | — | 3 | 03/12 | 0/5 | **No owner or reviewer.** [Minute #6](https://github.com/ISYS3462-Squad10HN/customer/issues/66) names Khôi for the rehearsal; still open (see follow-ups below). |
| #12 Teamwork evidence | In Progress | `ncpz`, `mpe1903` | `mpe1903` | 3 | 04/12 | see issue | **Independent reviewer still open.** The named reviewer is also an owner; a reviewer who is not an owner is still needed. |
| #31 PMS contract | Todo | — | — | 3 | 02/12 | 0/6 | **No owner or reviewer.** Still open (see follow-ups below). |
| #43 CP API mapping | Done | `mpe1903` | `ncpz` | 2 | 02/12 | 11/11 | Done; see Done-row verification below. |
| #44 Repository standards | Done | `ncpz` | `mpe1903`, `Vinhle1710` | 2 | 02/12 | 5/5 | Done; see Done-row verification below. |

### Done-row verification · 29 November

Each row names the DoD items I checked against the linked artefact. **Board status** is what the Project recorded on 29 Nov; **Audit result** is my finding against the evidence, and the two are kept separate. Where a DoD item is not evidenced by the artefact, the row is marked partially verified rather than treated as a pass.

| Done issue | Board status | DoD items | Linked evidence | Verified against the evidence | Audit result |
|---|---|---|---|---|---|
| #3 Roster | Done | 3 | [Merged README roster section](https://github.com/ISYS3462-Squad10HN/customer/blob/main/README.md#team-members--name--github-username-mapping-tw-e01), [PR #42 roster approval](https://github.com/ISYS3462-Squad10HN/customer/pull/42#pullrequestreview-6069644121) | Full names, GitHub accounts and roles in the README; roster independently reviewed and merged in PR #42. | **Verified.** |
| #7 Backend C4 | Done | 4 | [`C4-Views.md`](https://github.com/ISYS3462-Squad10HN/customer/blob/main/docs/design/C4-Views.md), [PR #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42) and [Phong's approval](https://github.com/ISYS3462-Squad10HN/customer/pull/42#pullrequestreview-6069644121) | One backend container and two backend component diagrams at the correct C4 abstraction; versioned diagrams linked with independent review. | **Partially verified.** The explicit item "align service boundaries, data ownership, contract and deployment map" is only partly evidenced: the shared payment and PMS interfaces are still open under #1 and #31. |
| #8 Frontend C4 | Done | 4 | [`C4-Views.md` frontend section](https://github.com/ISYS3462-Squad10HN/customer/blob/main/docs/design/C4-Views.md#frontend-container-diagram), [Khôi's frontend approval](https://github.com/ISYS3462-Squad10HN/customer/pull/42#pullrequestreview-6069418114) | Frontend container with Room Discovery and headless paged results components; responsibilities, technologies and communication labelled; versioned diagrams linked with independent review. | **Partially verified.** The explicit contract-alignment item rests on #1, which is still open. |
| #9 Responsive UX | Done | 4 | [`UX-Wireframes.md`](https://github.com/ISYS3462-Squad10HN/customer/blob/main/docs/design/UX-Wireframes.md), [`Requirements-Coverage.md`](https://github.com/ISYS3462-Squad10HN/customer/blob/main/docs/design/Requirements-Coverage.md), [PR #47](https://github.com/ISYS3462-Squad10HN/customer/pull/47) and [Phong's approval](https://github.com/ISYS3462-Squad10HN/customer/pull/47#pullrequestreview-6084575764) | Desktop and mobile wireframes; success, loading, empty, validation and error states; headless behaviour mapped to FE-L01–L05 and FE-U01–U02; independent review and hosted link check linked. | **Verified.** |
| #43 CP API mapping | Done | 11 | [PR #37](https://github.com/ISYS3462-Squad10HN/customer/pull/37) and its [`ncpz` approval](https://github.com/ISYS3462-Squad10HN/customer/pull/37#pullrequestreview-6068838182) | The CP API reference is mapped to the current squad contract and the gaps are documented; merged with an approving independent review. | **Verified.** The deliverable was the mapping and the gap list. Fixing the wire gaps belongs to #1 and #31 and does not make the mapping incomplete. |
| #44 Repository standards | Done | 5 | [PR #45](https://github.com/ISYS3462-Squad10HN/customer/pull/45) and its approvals from `Vinhle1710` and `mpe1903` | Repository and board standards merged with two approving independent reviews. | **Verified.** |

**Snapshot result (29 Nov).** All six Done Customer Portal issues have linked evidence. Four are verified against it (#3, #9, #43 and #44). Two are **partially verified** (#7 and #8), because an explicit alignment item depends on #1 and #31. The board still records all six as Done; that recorded status is separate from this audit finding. This is **not** a verified 0% invalid-Done rate: TW-U02 applies at the squad level to the whole package. On the same date, #2, #11 and #31 had no owner or reviewer, which breaks TW-S03 and TW-M02; #5 and #6 were past their deadlines; and #12 still needed an independent reviewer.

Vinh owns or co-owns 6 of the 14 M1 issues, and Hùng and Khôi do not own an M1 issue on the board. Under TW-S07, the owners of #2, #11 and #31 should be spread across the team.

### Follow-ups after 29 November

Each line names the change since the snapshot, as of 1 December 2026. "Issue assignment" means the assignee field on the GitHub issue; the Project board's own Owner/Reviewer field may still differ, and the board remains the source of truth for TW-S03.

- **#2 Project Charter.** Issue assigned to `mpe1903`. [PR #54](https://github.com/ISYS3462-Squad10HN/customer/pull/54) was merged by `mpe1903` on 1 December. Khôi gave the independent review ([approval](https://github.com/ISYS3462-Squad10HN/customer/pull/54#pullrequestreview-6132187713)), and `s4045608` and `mpe1903` also approved. All three approvals were on `dacd41c`. The later commits (lecturer, roster, retrospective column, handoff wording and typed signatures) were pushed after those approvals and merged without a fresh review. The issue was closed when the PR merged; the Canvas submission is still to be done.
- **#6 Data models.** Issue now assigned to `s4045608`.
- **#10 Design report.** Issue now assigned to `Vinhle1710` and `s4045608`.
- **#31 PMS contract.** Issue assigned to `ncpz` and `Vinhle1710`. The joint contract and an independent reviewer who is not the owner are both still open. The first partner-squad reply arrived on 29 Nov; that unblocks engagement but does not close the owner-reviewer decision.
- **#11 Interview traces.** Issue now assigned to `khoile4058565`, matching the rehearsal action Minute #6 gave Khôi. The rehearsal itself and its feedback are still to be recorded in #11.
- **#12 Teamwork evidence.** Issue assigned to `ncpz`, `Vinhle1710` and `mpe1903`. It still needs a reviewer who is not an owner, so it does not yet meet TW-M02.
- **Stand-up records (TW-S04).** On 1 December the six PDF minutes were moved onto the Project board and the `docs/Meeting Minute/` folder was removed. Two separate facts, both checked through the GitHub API at 21:37 ICT on 1 December:
  - **Issue creation:** [#61–#66](https://github.com/ISYS3462-Squad10HN/customer/issues?q=label%3Astandup) were created between 21:07:00 and 21:07:31 ICT on 1 December, each linking its source PDF at a pinned commit.
  - **Project placement:** all six are items on the Customer Portal Project with **Stage = Documentation**; the field was set between 21:07:15 and 21:08:18 ICT. [Stage Board, filtered to stand-up records](https://github.com/orgs/ISYS3462-Squad10HN/projects/4/views/1?filterQuery=label%3Astandup).
  - **Original filing (recovered record, checked 21:55 ICT on 1 December):** all six PDFs first reached the board together in [PR #48](https://github.com/ISYS3462-Squad10HN/customer/pull/48) (commit `c724603`). Its card was created in **Documentation** on 27 November at 18:40:07 ICT, and the PR merged at 18:59:43 ICT. Against the end times recorded in the PDFs, **Minute #6** (ended 18:30 on 27 Nov) was filed within 24 hours. **Minutes #1–#5** (ended 20:30 on 10, 13, 19, 21 and 24 Nov) missed the window by about 17, 14, 8, 6 and 3 days. The same table is in [#12](https://github.com/ISYS3462-Squad10HN/customer/issues/12).
  - The 1 December issues above are a migration of those records, not the original filing. Their timestamps establish nothing about the November 24-hour window.
  - **Still open:** the PDFs record decisions and action items only, so each issue marks Did and Blocks as not recorded until members confirm. Phong and [Nam](https://github.com/ISYS3462-Squad10HN/customer/issues/66#issuecomment-7314565784) confirmed Minute #6's 17:30–18:30 ICT time retrospectively, and Nam confirmed communication delays as his blocker. Vinh's, Khôi's and Hùng's confirmations, the unconfirmed 20:00–20:30 end times of Minutes #1–#5, and every other member's Did / Do / Blocks remain open. The corrected PDF stays linked from [#66](https://github.com/ISYS3462-Squad10HN/customer/issues/66).

**Merges since the snapshot · through 1 December 2026, 21:37 ICT.** Five Team 19 PRs merged after 29 November up to this cutoff, checked across `customer` and `api-contract`. Later merges are not covered here.

| Pull request (merged, ICT) | Author | Merged by | Approved before merge | Finding |
|---|---|---|---|---|
| [customer #52](https://github.com/ISYS3462-Squad10HN/customer/pull/52) · 30 Nov 16:10 | `khoile4058565` | `ncpz` | `s4045608` ([approval](https://github.com/ISYS3462-Squad10HN/customer/pull/52#pullrequestreview-6103324527)), `ncpz` ([approval](https://github.com/ISYS3462-Squad10HN/customer/pull/52#pullrequestreview-6109383050)) | Approved on the merged commit. Nam verified these approvals. |
| [api-contract #8](https://github.com/ISYS3462-Squad10HN/api-contract/pull/8) · 1 Dec 11:36 | `Vinhle1710` | `s4045608` | `ncpz` ([approval](https://github.com/ISYS3462-Squad10HN/api-contract/pull/8#pullrequestreview-6124518528)) | Approved on the merged commit. |
| [customer #54](https://github.com/ISYS3462-Squad10HN/customer/pull/54) · 1 Dec 20:55 | `ncpz` | `mpe1903` | `khoile4058565`, `s4045608`, `mpe1903` | Approved on `dacd41c`; later commits were merged without a fresh review (see #2 above). |
| [api-contract #10](https://github.com/ISYS3462-Squad10HN/api-contract/pull/10) · 1 Dec 21:13 | `Vinhle1710` | `Vinhle1710` | `ncpz` ([approval](https://github.com/ISYS3462-Squad10HN/api-contract/pull/10#pullrequestreview-6132680355)) | Approved on the merged commit (`6b7e1c1`). |
| [api-contract #3](https://github.com/ISYS3462-Squad10HN/api-contract/pull/3) · 1 Dec 21:25 | `Vinhle1710` | `Vinhle1710` | `ncpz` ([approval](https://github.com/ISYS3462-Squad10HN/api-contract/pull/3#pullrequestreview-6133114085)) | Approved on the merged commit (`85ad7d9`). |

## Independent review check · 29 November 2026 snapshot

TW-M02 and the [repository standards](../Repository-Standards.md) require a teammate's approving review before a pull request merges. This is a **dated snapshot** of every Team 19 merge up to 29 November 2026 (PRs merged after 29 November are listed under "Merges since the snapshot" above).

The five merges without a pre-merge approval already happened; the aim here is a dated record, not a backfilled approval. Where a teammate has since looked at the merged content, that is a **later verification note** — it is not treated as an approval before merge.

| Pull request | Author | Merged by | Approved before merge | Finding (29 Nov snapshot) |
|---|---|---|---|---|
| [customer #23](https://github.com/ISYS3462-Squad10HN/customer/pull/23) | `Vinhle1710` | `mpe1903` | `mpe1903` | Approved before merge. Reverted in #35. |
| [customer #35](https://github.com/ISYS3462-Squad10HN/customer/pull/35) | `mpe1903` | `mpe1903` | — | No pre-merge approval. Mechanical revert of #23. A later verification note can document the evidence. No pre-merge approval was recorded. |
| [customer #36](https://github.com/ISYS3462-Squad10HN/customer/pull/36) | `mpe1903` | `mpe1903` | — | No pre-merge approval. Re-land of the content already approved in #23. A later verification note can document the evidence. No pre-merge approval was recorded. |
| [customer #37](https://github.com/ISYS3462-Squad10HN/customer/pull/37) | `mpe1903` | `ncpz` | `ncpz` | Approved before merge. |
| [customer #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42) | `Vinhle1710` | `ncpz` | `s4045608`, `ncpz`, `khoile4058565`, `mpe1903` | Approved before merge. |
| [customer #45](https://github.com/ISYS3462-Squad10HN/customer/pull/45) | `ncpz` | `ncpz` | `Vinhle1710`, `mpe1903` | Approved before merge. |
| [customer #47](https://github.com/ISYS3462-Squad10HN/customer/pull/47) | `khoile4058565` | `khoile4058565` | `mpe1903` | Approved before merge. |
| [customer #48](https://github.com/ISYS3462-Squad10HN/customer/pull/48) | `mpe1903` | `mpe1903` | — | No pre-merge approval. Meeting minutes record only. A later verification note can document the evidence. No pre-merge approval was recorded. |
| [customer #49](https://github.com/ISYS3462-Squad10HN/customer/pull/49) | `mpe1903` | `mpe1903` | — | No pre-merge approval. Meeting minutes record only. A later verification note can document the evidence. No pre-merge approval was recorded. |
| [customer #51](https://github.com/ISYS3462-Squad10HN/customer/pull/51) | `khoile4058565` | `s4045608` | `s4045608` | Approved before merge. |
| [api-contract #1](https://github.com/ISYS3462-Squad10HN/api-contract/pull/1) | `Vinhle1710` | `mpe1903` | — (review-comment left pre-merge, not a formal approval) | No pre-merge approval. A later verification note can document the evidence. |
| [api-contract #5](https://github.com/ISYS3462-Squad10HN/api-contract/pull/5) | `Vinhle1710` | `ncpz` | `ncpz` | Approved before merge. |

**Snapshot result (29 Nov):** 7 of 12 merges up to 29 Nov have an approving review from a teammate before merge. Five do not — #35, #36, #48 and #49 in `customer`, and #1 in `api-contract` — and are kept as a dated record. For TW-M02, future merges should keep to the pre-merge approval rule; we do not retroactively relabel these five.

**Note.** `api-contract #7` was merged without review by `Quang6574`, who is not in Team 19, and is outside the Team 19 tally. Raise it with the Provider Portal team through the api-contract tracker.
