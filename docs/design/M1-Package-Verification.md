# M1 Team 19 Canvas package verification

**Deadline: 4 December 2026 at 18:00 ICT.** The [Canvas M1 brief](https://rmit.instructure.com/courses/181252/assignments/1300956) requires one ZIP per team with **Resources** and **Deliverable documents**. Vinh uploads Team 19’s Customer Portal ZIP only. Team 20 submits separately; do not include its report or forms. This preflight does not verify or submit an actual archive. Record the evidence in [#12](https://github.com/ISYS3462-Squad10HN/customer/issues/12).

## Check the extracted Team 19 ZIP

- **Deliverable documents:** Final [Customer Portal report (#10)](https://github.com/ISYS3462-Squad10HN/customer/issues/10) with the team and squad data models, frontend and backend architecture and justification; the completed [official contribution declaration](https://rmit.instructure.com/courses/181252/files/56375699?wrap=1); and the signed [official charter (#2)](https://github.com/ISYS3462-Squad10HN/customer/issues/2). Compare the charter with the verified SHA-256 in #2 and confirm Vinh is using the reviewed workbook. Keep private forms in the private handoff.
- **Resources:** Include referenced figures and supporting files. Open the exported report from the extracted ZIP and check readability and references. Check the six rendered C4 views: backend and frontend containers; Commerce, Regional Engagement, Room Discovery, and headless paged results component views. The system context diagram is additional. If the shared model is too large to read inline, include a full-size asset in Resources and link to it from the report. A passing Markdown link check does not verify the export.

## Verify the same squad model across the separate packages

The [lecturer’s clarification](https://rmit.instructure.com/courses/181252/discussion_topics/3258114) requires the same squad model in both teams’ submissions. Hùng checks the Team 19 extraction and compares it with independently verified evidence from Team 20’s separate package. Record both results, actual paths and the agreed immutable revision in [#6](https://github.com/ISYS3462-Squad10HN/customer/issues/6).

The reviewed candidate is [`49c1fd1`](https://github.com/ISYS3462-Squad10HN/customer/blob/49c1fd1ebf65555553e494755bb9a5869991094b/docs/design/Squad-Data-Model.md), Git blob `db7ec2d100b832975c485ac595e163d752e6fb61`. Do not treat it as confirmed until both teams adopt it. The prior `0cc36d1` is historical, not a fallback. The diagrams alone do not distinguish the two revisions. Where the source Markdown is included, run `git hash-object --no-filters -- "<extracted source file>"` and compare it with the agreed blob. For a model embedded in the report or exported as an image, verify the rendered content and its reviewed source revision; do not compare PDF or image bytes to the Markdown blob.

Team 19’s separate CP model was updated in [#125](https://github.com/ISYS3462-Squad10HN/customer/pull/125) at [`ac9341c`](https://github.com/ISYS3462-Squad10HN/customer/blob/ac9341c1c5947339c027602bf98187cd99ac5ca5/docs/design/Customer-Data-Model.md), Git blob `50740090b27e1342c11c5319e4a54e67e9d47f3d`. Its content need not match the PP subsystem ERD. Record the reviewed source used in the report.

## Record the exact archive and submission

1. Compute SHA-256 of the exact Team 19 ZIP checked above. On Windows use `(Get-FileHash -LiteralPath "<reviewed ZIP path>" -Algorithm SHA256).Hash`; on Linux use `sha256sum -- "<reviewed ZIP path>"`; on macOS use `shasum -a 256 -- "<reviewed ZIP path>"`. Record filename, checksum, and reviewed package evidence in #12. If rebuilt, recheck the contents and record the new checksum.
2. Vinh matches the checksum to the exact file he selects for Canvas and records Team 19’s upload receipt in #12. Do not record submission from a checklist, link or hash alone.
3. Track [GitHub teamwork evidence and access](https://github.com/orgs/ISYS3462-Squad10HN/projects/4) separately. TW-E03 in the [Common Requirements](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1) refers to a squad deliverable ZIP on GitHub; it does not change M1’s Team 19 Canvas scope. This checklist does not authorize publication of signed forms.
