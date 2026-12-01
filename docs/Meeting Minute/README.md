# Milestone 1 meeting evidence

This index records what Team 19 can verify for TW-S04. The PDFs list decisions and action items. An attendee-confirmed record supplies each member's **Did / Do / Blocks**. A timestamped Project item or activity entry supplies the filing evidence for the 24-hour window. Track outstanding checks in [teamwork issue #12](https://github.com/ISYS3462-Squad10HN/customer/issues/12).

## Minute #6 · 17:30–18:30 ICT, 27 November 2026 · confirmed by Phong, pending the other attendees

Phong (`mpe1903`) confirmed on **30 November 2026** that the stand-up ran **17:30–18:30 ICT** and corrected the time field in the PDF that day. The value of **20:00–20:30** added in [PR #49](https://github.com/ISYS3462-Squad10HN/customer/pull/49) at 19:20:55 ICT was wrong.

The only timing claim the repository supports is that the first draft (18:39 ICT) and [PR #48](https://github.com/ISYS3462-Squad10HN/customer/pull/48) merge (18:59:43 ICT) both fell **after** the reported stand-up end of 18:30 ICT. Both timestamps also fall **inside** the [lecturer progress meeting](https://github.com/ISYS3462-Squad10HN/customer/issues/50) slot of 18:30–19:30 ICT; the repository does not place them before that slot. **Nam, Vinh, Khôi and Hùng have not confirmed the time yet**, and the 24-hour Project **Documentation** filing evidence is also not yet established, so this remains a one-attendee confirmation until both are recorded.

## Record and filing check

The [Project Stage Board](https://github.com/orgs/ISYS3462-Squad10HN/projects/4/views/1) shows the batch PRs in Documentation. The PR timestamps establish repository history. For each stand-up, attach the original Project item or timestamped Project activity and compare its filing time with the confirmed end time.

| PDF | Date recorded in PDF | Did / Do / Blocks | Individual Project filing |
|---|---|---|---|
| [Minute #1](Meet_Min_1.pdf) | 10 Nov 2026 | Member updates pending verification | Original filing evidence pending |
| [Minute #2](Meet_Min_2.pdf) | 13 Nov 2026 | Member updates pending verification | Original filing evidence pending |
| [Minute #3](Meet_Min_3.pdf) | 19 Nov 2026 | Member updates pending verification | Original filing evidence pending |
| [Minute #4](Meet_Min_4.pdf) | 21 Nov 2026 | Member updates pending verification | Original filing evidence pending |
| [Minute #5](Meet_Min_5.pdf) | 24 Nov 2026 | Member updates pending verification | Original filing evidence pending |
| [Minute #6](Meet_Min_6.pdf) | 27 Nov 2026 · 17:30–18:30 | Derived from repository, see below | Original filing evidence pending |

## Confirm the stand-up updates

For each meeting, confirm the actual date, start and end time in ICT, attendees and each person's update. Record who confirmed it and when. For historical records, use **Unconfirmed** where a detail is missing. Use **None** for blockers only if the member confirms they had none. File each new record via the [stand-up form](https://github.com/ISYS3462-Squad10HN/customer/issues/new?template=standup.yml) in Project **Documentation** within 24 hours.

### Minute #6 · repository-derived reconstruction (not a member record)

This table is **not** what members said at the stand-up. It is reconstructed from repository and GitHub activity between Minute #5 (24 Nov) and the meeting start (17:30 ICT, 27 Nov), to surface evidence that is already visible. Each member still needs to confirm or correct their own row. **Did** lists only what the GitHub record supports (PRs, commits, reviews). **Do** copies the Minute #6 action items verbatim. **Blocks** is **Unconfirmed** unless the member adds one. None of these rows has been confirmed by the member yet.

| Member | Did (GitHub record only) | Do (from Minute #6) | Blocks |
|---|---|---|---|
| Nam (`ncpz`) | Merged repository and board standards ([PR #45](https://github.com/ISYS3462-Squad10HN/customer/pull/45)); merged Vinh's M1 design PR #42 ([`0cc36d1`](https://github.com/ISYS3462-Squad10HN/customer/commit/0cc36d1004e9351f3e9e85e82e922dc618d7058c), 26 Nov); reviewed [PR #37](https://github.com/ISYS3462-Squad10HN/customer/pull/37) and requested changes, then approved [PR #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42) | Contribution declaration and submission audit (#12); agree one squad submitter with PP by 03/12 | Unconfirmed |
| Vinh (`Vinhle1710`) | Authored the M1 design changes in [PR #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42), merged by Nam: C4 context view, per-service data stores, payment and refund flow, Kafka SCRAM/TLS; approved PR #45 | Finalise data models (#6) and the design report (#10) by 02/12 | Unconfirmed |
| Phong (`mpe1903`) | Mapped the CP API to the squad contract ([PR #37](https://github.com/ISYS3462-Squad10HN/customer/pull/37), closes #43); re-landed the M1 design with Group10HN links (PR #36); approved PRs #42, #45, #47 | Move the charter into the official template and record it under #2 by 02/12 | Unconfirmed |
| Khôi (`khoile4058565`) | Merged responsive UX states for search, checkout and Trips ([PR #47](https://github.com/ISYS3462-Squad10HN/customer/pull/47)); approved PR #42 | Rehearse the interview feature traces (#11) by 03/12 | Unconfirmed |
| Hùng (`s4045608`) | Approved and commented on [PR #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42); updated his role in the roster (`8c7169c`) | Review the six quality trade-offs (M1-P03) by 02/12 | Unconfirmed |

Items that attendees said but the repository cannot source — for example "prepared the M1 report and evidence", or a specific blocker — stay out of this table until the named member confirms them. A dated Project **Documentation** item or a timestamped activity entry establishes the 24-hour filing evidence; the repository commit time does not.

## Named actions awaiting confirmation

| Person named in Minute #6 | Listed action | Ownership follow-up |
|---|---|---|
| Phong | Move the charter into the official template by 2 December | Confirm execution of this action and agree the overall owner for [charter issue #2](https://github.com/ISYS3462-Squad10HN/customer/issues/2). |
| Khôi | Rehearse the feature traces by 3 December | Confirm the rehearsal action and agree the overall owner for [interview issue #11](https://github.com/ISYS3462-Squad10HN/customer/issues/11). |

The linked issues require a team decision before the overall owners are entered on the Project.
