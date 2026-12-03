# M1 squad package verification

**Status: preflight only.** This checklist does not approve the report, record a signature, assemble a ZIP, or confirm any Canvas upload. Keep [Customer #12](https://github.com/ISYS3462-Squad10HN/customer/issues/12) open and record final evidence there. The internal checkpoint is **2 December**. The public release window opens **3 December 2026 at 18:00 ICT** per [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1); the [Canvas submission](https://rmit.instructure.com/courses/181252/assignments/1300956) is due **4 December 2026 at 18:00 ICT**.

## Verify the two team folders

| Package check | Where to verify | Evidence to record in #12 |
| --- | --- | --- |
| Customer Portal (Team 19) | [Report #10](https://github.com/ISYS3462-Squad10HN/customer/issues/10), [data model #6](https://github.com/ISYS3462-Squad10HN/customer/issues/6), [approved design baseline #42](https://github.com/ISYS3462-Squad10HN/customer/pull/42) | Exact paths and reviewed revisions for the report, C4 views and portal model. Recheck the actual report revision and its independent review. |
| Provider Portal (Team 20) | [Full report #7](https://github.com/ISYS3462-Squad10HN/provider/issues/7), [Provider ERD #3](https://github.com/ISYS3462-Group10HN/provider/issues/3) | Exact paths and reviewed revisions for the report, C4 views and portal model. [Provider #49](https://github.com/ISYS3462-Squad10HN/provider/issues/49) tracks the ERD narrative, not the full report. |
| One identical squad model in both folders | [Model pin and verification owner discussion in Customer #6](https://github.com/ISYS3462-Squad10HN/customer/issues/6) | Both actual extracted paths, their blob hashes and the pin used. See check below. |
| Team 19 charter and contribution declaration | [Charter #2](https://github.com/ISYS3462-Squad10HN/customer/issues/2), [official declaration template](https://rmit.instructure.com/courses/181252/files/56375699?wrap=1) | Signed, independently reviewed official charter and completed declaration with contribution evidence. Typed names and a draft review do not establish signatures. |
| Team 20 charter and contribution declaration | Team 20 signed charter link to be recorded in #12; [declaration #52](https://github.com/ISYS3462-Squad10HN/provider/issues/52) | Exact links to the signed charter, completed declaration and contribution evidence. |
| Teamwork and access | [Customer Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4), [issue #12](https://github.com/ISYS3462-Squad10HN/customer/issues/12) | Actual dated stand-up items in Documentation; separately recorded sprint review and Retrospective Meeting items; marker access, publication status and review evidence. Repo PDFs and reconstructed board history do not verify original filing dates. |

## Model versions for the package

The reviewed replacement candidate for the shared squad model is [PR #73 at `49c1fd1`](https://github.com/ISYS3462-Squad10HN/customer/blob/49c1fd1ebf65555553e494755bb9a5869991094b/docs/design/Squad-Data-Model.md), Git blob `db7ec2d100b832975c485ac595e163d752e6fb61`. Both teams still need to confirm the same revision in [#6](https://github.com/ISYS3462-Squad10HN/customer/issues/6). Until both teams confirm the final revision, leave package verification pending. Hùng checks both extracted copies against the agreed pin and records their paths and results; the diagrams alone cannot distinguish the two revisions.

The [CP model at `1e375a1`](https://github.com/ISYS3462-Squad10HN/customer/blob/1e375a199a311657683b7a86c3e155ca1ba0a048/docs/design/Customer-Data-Model.md) has Git blob `dbe27ea72236c62422ebaebfd7a1fda34d26c1d9`. The older CP model cited in #6 has blob `925b38e100be825c8fa46fe641f8da4ae24c1e42`. Review the changes, select and record the CP model revision for the package, and verify the extracted CP copy against it. If later edits change the model, record the reviewed replacement commit and blob before packaging. The CP and PP subsystem models are separate from the shared squad model.

## Compare actual extracted copies

1. Obtain the final candidate ZIP from the team and extract it into a scratch folder. Locate the shared squad logical model in each of the two team folders; record the two actual relative paths. The separate CP and PP subsystem models are not expected to match.
2. The earlier [`Squad-Data-Model.md` at `0cc36d1004e9351f3e9e85e82e922dc618d7058c`](https://github.com/ISYS3462-Squad10HN/customer/blob/0cc36d1004e9351f3e9e85e82e922dc618d7058c/docs/design/Squad-Data-Model.md), blob `70bcc3e9400c0705a9c0f3e653a554112832a3a3`, is the historical pin. It is not a fallback while the teams' selection is pending. Once both teams confirm the reviewed version, record its immutable revision and expected blob under #6, then compare both folders to that pin. Do not use mutable `main` as the pin.
3. Run `git hash-object --no-filters -- "<actual extracted path>"` on each model file. Both results must match each other and the expected blob exactly. If either differs, update the candidate package and recheck the extracted copies before recording a pass.

## Submit once and record the receipt

- [ ] From the exact candidate ZIP used for the extracted-folder checks above, compute the SHA-256 of the **whole ZIP** (Windows PowerShell: `(Get-FileHash -LiteralPath "<reviewed ZIP path>" -Algorithm SHA256).Hash`; Linux: `sha256sum -- "<reviewed ZIP path>"`; macOS: `shasum -a 256 -- "<reviewed ZIP path>"`). Record the reviewed artifact link, filename, SHA-256 and both verified folder paths in #12. If the archive is rebuilt, repeat the archive checks and record the new hash.
- [ ] Vinh confirmed he is the Canvas uploader for the combined ZIP; record the submission receipt in #12.
- [ ] Immediately before uploading, the confirmed uploader computes SHA-256 for the exact local ZIP selected for Canvas and compares it with the recorded hash (hex letter case does not matter). Do not submit on mismatch. If it matches, upload that file without renaming or replacing it between the check and selection. Record the matched hash, uploaded filename and Canvas receipt in #12; the receipt is not itself a file checksum. If Canvas makes the submitted file downloadable, check that its whole-file SHA-256 matches as well. Do not mark it submitted before the receipt is available.
