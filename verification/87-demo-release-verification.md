# M2 demo and release ZIP verification

Related #87. Use this checklist with [Provider #115](https://github.com/ISYS3462-Squad10HN/provider/issues/115) for the one Squad 10 submission. Start with every check open. Repeat affected checks whenever the archive changes. Hùng verifies the final archive and Vinh uploads the reviewed copy to Canvas.

## Handoff dates

| When | Handoff |
| --- | --- |
| 10 January 2027 ICT | Rehearse both portals with the candidate revisions, the [staging evidence from #81](https://github.com/ISYS3462-Squad10HN/customer/issues/81) and [deployment and recovery evidence from #84](https://github.com/ISYS3462-Squad10HN/customer/issues/84). Record blocked journeys and who can unblock them. |
| 11 January ICT | Reconcile Team 19 and Team 20 contribution records against the named GitHub accounts. Collect both declarations and the teamwork evidence under [#106](https://github.com/ISYS3462-Squad10HN/customer/issues/106). |
| 12 January ICT | Hùng independently opens a fresh extraction and checks the exact final ZIP and its manifest with Team 20. Give Vinh the reviewed filename, byte size, SHA-256 and unresolved items. |
| 13 January, 18:00 ICT | Canvas deadline recorded in [#87](https://github.com/ISYS3462-Squad10HN/customer/issues/87). Verify current Canvas instructions before submission. Vinh records the actual receipt after uploading. |

[Canvas M2 brief](https://rmit.instructure.com/courses/181252/assignments/1300957) · [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1) · [Lecturer discussion](https://rmit.instructure.com/courses/181252/discussion_topics/3258114)

## Named file manifest

Replace each blank with the actual path from the archive. Expand grouped rows to one entry per file. For files submitted separately through Canvas, confirm the placement the brief permits and record the exact submitted filename in the restricted checklist. Keep the published copy free of private submission records.

| Required content | Path or exact filename | Owner and revision or date | Checked in clean extraction or submission handoff |
| --- | --- | --- | --- |
| Customer Portal source, setup and deterministic seed/reset | | | |
| Provider Portal source, setup and deterministic seed/reset | | | |
| API contract and adopted REST/Kafka revisions | | | |
| Team 19 required documents and design evidence | | | |
| Team 20 required documents and design evidence | | | |
| Customer and Provider deployment and recovery evidence | | | |
| Joint demo runbook and sanitized case index | | | |
| Squad charter and teamwork records | | | |
| Team 19 GitHub contribution statistics and account mapping | | | |
| Team 20 GitHub contribution statistics and account mapping | | | |
| Team 19 contribution declaration | | | |
| Team 20 contribution declaration | | | |

## Clean extraction

- [ ] Record the reviewed archive filename, bytes and SHA-256. On Windows, use `Get-Item -LiteralPath $archive` and `Get-FileHash -LiteralPath $archive -Algorithm SHA256` with `$archive` set to the assembled candidate. Extract into a new directory and open the project from there.
- [ ] Check every manifest entry from the extracted tree. Open the documents and diagrams, follow the setup steps for both portals, load the seeded data and run the first healthy journey. Record the CP, PP and API revisions and any setup step that depended on the author’s machine.
- [ ] Open the pinned contract and checked evidence links using the access the markers will have. Coordinate changes to repository visibility with the repository owner under TW-E02. Check the archive for secrets and private records before sharing or publishing any copy.
- [ ] Check that both declarations and the contribution statistics cover all named accounts. Keep declaration disputes separate from peer feedback and follow the Canvas 12-hour dispute window recorded in #87.
- [ ] Record each missing file, broken link or failed startup with its owner. For a rebuilt archive, recalculate the hash, extract again, and verify the corrected files and their dependent steps.

## Joint rehearsal

| Sequence | What each owner demonstrates | Evidence to record |
| --- | --- | --- |
| Setup and access | Show both reviewed portal versions, the deployment topology, authorized entry and one successful health check. | Builds, running image digests, reviewed deployment receipt and any fixture dependency. |
| Discovery and purchase | Show a current owner quote, payment state, the original order in Trips after reload, and any adopted shared-booking path the team can verify. | Case IDs from #81, owner route, actual PP/PMS exchange where available, and a recovery example. |
| Cancellation and refund | Show the submitted request, the owner decision and the separate refund state. If the approved environment is unavailable, label the fixture and list what remains untested. | #86 and #93 results, redacted transition timeline and the associated acceptance mode. |
| Reviews and Ratings | Show eligibility, writing/edit/archive and the Provider Ratings request. Demonstrate standby replay or show its recorded, reviewed evidence from #103. | Owned review result, exact Ratings trace and tested CP/PP digests. |
| Regional engagement and deployment recovery | Show the selected journey and one meaningful outage/recovery case. Each owner explains the relevant frontend/backend decisions and trade-offs. | Evidence links, operator and independent review. |

Record each dependency as fixture, signed Testing, live PP or live PMS. Reuse the result and case ID from #81 when the demo shows the same run.

Use the signed Testing record to identify the rehearsal build. Under the [canary deferral](../docs/decisions/ADR-003-canary-pre-releases.md), a GitHub pre-release skips publication and provides no deployable image. Keep the ZIP checksum and the deployed component digests as separate evidence.

## Final handoff

- [ ] Hùng and the Team 20 reviewer sign off on the filename, size and SHA-256 of the exact archive, the manifest results, build revisions and any open item before Vinh uploads. A changed checksum requires a new sign-off after the affected checks are repeated.
- [ ] Download the squad ZIP attachment intended for submission and compare its length and SHA-256 with the reviewed copy. GitHub's generated source archives contain only the individual repository. If Canvas provides a downloadable copy, compare that too. Otherwise record the receipt and mark Canvas byte verification unavailable.
- [ ] Record the final marker-access check, the sanitized evidence index, and the receipt location in [#87](https://github.com/ISYS3462-Squad10HN/customer/issues/87) and coordinate the Provider handoff in [Provider #115](https://github.com/ISYS3462-Squad10HN/provider/issues/115).
