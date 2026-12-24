# Customer Portal repository and documentation standards

RoomScanner Customer Portal is maintained by Team 19 in Squad 10. [Customer Portal Project](https://github.com/orgs/ISYS3462-Squad10HN/projects/4)

## Where each record lives

| Record | Source of truth |
|---|---|
| Requirement IDs, tiers, amendments and deadlines | The current Canvas specifications and lecturer announcements. The CP coverage matrix links each applicable ID to its design and acceptance evidence. [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1) · [Customer Portal SRS v1.2](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1) · [Provider Portal SRS v1.3](https://rmit.instructure.com/courses/181252/files/57646823?wrap=1) · [CP coverage matrix](design/Requirements-Coverage.md) |
| CP design and implementation | The report, C4 views, data models and UX in [docs/design](design/README.md). Decisions live in [docs/decisions](decisions/README.md). The implementation and deployment files show what actually runs on a given revision. The [evidence register](design/M1-Submission-Readiness.md) links the Milestone 1 package. |
| CP–PP wire contract | The squad's [API contract repository](https://github.com/ISYS3462-Squad10HN/api-contract). It owns versioned REST and Kafka definitions and the integration matrix. CP design can record agreed behaviour while a linked contract issue tracks its publication into the schema. [API #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11) and [CP #98](https://github.com/ISYS3462-Squad10HN/customer/issues/98) |
| Shared PMS | The versioned agreement in [pms-master](https://github.com/RMIT-Squad-9-System-Architecture/pms-master). CP shows PMS as an external subsystem and links its approved interface and evidence through the [M2 interface tracker](https://github.com/ISYS3462-Squad10HN/customer/issues/98) and [shared journey](https://github.com/ISYS3462-Squad10HN/customer/issues/40). Preserve the [M1 record](https://github.com/ISYS3462-Squad10HN/customer/issues/31). |
| Work, decisions in review and delivery evidence | The issue owns scope, requirement IDs and its Definition of Done. The Project owns stage, deadline, estimate and peer reviewer. The PR owns the diff, checks and review conversation. Link evidence back to the issue. |
| Component release evidence | The release page holds the change list and the published image, digest, source commit and run. The deployment record comes from the `release-COMPONENT` artifact of the release run, which expires after 90 days, so keep a copy. The [changelog](../CHANGELOG.md) summarises every tagged release. |

## Issue, pull request and board

Use one issue for a verifiable deliverable. Record the requirement IDs, the expected result and applicable failure cases. Add an owner, deadline and effort estimate before selecting it for a sprint. Give each task a checklist for verification, review, integration, documentation and, where required, deployment. Set the GitHub milestone and label by area so the task is findable in the repository and on the Project.

| Stage | Evidence for the transition |
|---|---|
| Product Backlog | The issue describes the need, its parent or dependency and any applicable requirement IDs. |
| Sprint Backlog | The owner, deadline, estimate, milestone and Definition of Done are recorded. |
| In-Progress | Work has started. The issue links to the working PR or evidence and records blockers as they arise. |
| Review | The PR or document is ready for review. Set **Peer reviewer** on the issue card and request that reviewer on the PR. Record how the author resolved feedback on the issue. |
| Staging | The current revision has peer approval and is ready for integration. Record the integrated or merge-candidate revision, interaction and regression checks, and results before advancing. |
| Deployment | For Milestone 2 development, record the deployed revision or image, target environment, and Dockerized smoke or acceptance results. Milestone 1 has a deployment exemption. |
| Done | The owner and reviewer can trace every applicable checklist item to evidence. Close the issue as completed, then verify its Stage and Status. |
| Documentation | Contract work and factual meeting records. File at least two stand-up records a week, each within 24 hours, with each member's did, do and blocks. Record the review and retrospective at the end of each sprint. [Stand-up records](https://github.com/ISYS3462-Squad10HN/customer/issues?q=label%3Astandup) |

On a PR targeting `main`, use a closing link only when merging the PR completes the linked task. Use a plain issue reference when deployment, partner confirmation or another PR is still needed, and check the PR's Development sidebar for an unintended auto-close link before merging. Record a non-closing link to the merged PR on the still-open issue. For a task that will close on merge, record the completed checklist evidence before merging. Use a parent issue for a deliverable that spans several PRs. Link each child to the work it owns. [GitHub issue linking](https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/linking-a-pull-request-to-an-issue)

Use regular merge commits for pull requests into `main`. Each merge preserves the individual commits and gives the PR an explicit integration point in the repository history. Before merging, verify peer approval of the current revision, resolution of any feedback and the applicable checks. The active `main` ruleset requires a PR, one approval and `CI required`, and blocks force pushes and branch deletion. The [Protect main ruleset](https://github.com/ISYS3462-Squad10HN/customer/rules/29085050) dismisses approvals when the reviewed diff changes and requires all review threads to be resolved. After pushing a fix or updating the branch, check the latest diff and CI run. Request a fresh review if the approval is stale. Reply to each thread with the fix or agreed decision before resolving it. An ordinary issue or PR comment does not create a blocking review thread. Repository visibility follows TW-E02 and the lecturer's release window. [GitHub merge methods](https://docs.github.com/en/pull-requests/reference/pull-request-merges) · [GitHub branch protection](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches)

For changes to these two review settings, record the current rules, bypass actors, open PR approvals and unresolved threads first. Check PRs targeting other branches again when they retarget to `main`. After applying the change, compare the effective rules with the snapshot. If a rollback is needed, restore only the two previous review settings and verify the required checks and branch protections again. See [GitHub ruleset behaviour](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets).

Open CP issues and PRs enter the Project through its native intake workflow. The owner sets **Stage** on intake and keeps it current with the linked issue or PR. **Status** is the summary field. Use Todo for intake and selected work that has yet to start, In Progress for started work, and Done for completed work. A cancelled issue uses GitHub's Not planned reason. Moving Status on the board leaves the issue open or closed as recorded in GitHub. The workflows can reflect a merge or closure in Status. The owner sets the course Stage from the evidence. [Project workflows](https://github.com/orgs/ISYS3462-Squad10HN/projects/4/workflows) · [GitHub Projects automation](https://docs.github.com/en/issues/planning-and-tracking-with-projects/automating-your-project/using-the-built-in-automations)

## Verify the tracking records

Run `python -I scripts/check-project.py` with read access to the CP repository and Project 4. Use `--include-api` with access to both repositories. This is a read-only check of open records. It runs locally because project access is separate from the default PR token. Run `python -I scripts/test-project.py` for offline tests.

- Put the estimate on each executable issue. Record the planned hours in **Effort (hours)** and set **Estimate** to the largest size that does not exceed them: 1, 2, 3 for 3 to 4 hours, 5 for 5 to 7 hours and 8 for 8 hours or more. A parent that only aggregates work uses a standalone line such as `Effort roll-up: #91, #89`. A decision whose work is already included in another estimate uses `Effort included in: #11`. Use actual same-repository issue numbers. A missing leaf estimate, cycle, duplicate reference or second estimate on the parent needs correction. Count each delivery task once. The checker reports a leaf that two branches of one roll-up reach.
- For Milestone 2, set **M2 Cycle** on a task with planned hours to the period that contains the deadline. A roll-up parent spans cycles and leaves it empty. The checker reports a task whose cycle and deadline disagree.
- Start a line with `Related #123` on the PR. A bullet is fine. The checker also accepts Refs, Tracks or Part of and recognizes native closing references to open tasks in this repository. Do not repurpose an unrelated issue to satisfy a check.
- Link each PR back on the issue it names. A link counts by its target, so a caption cannot point at another repository, and an issue link does not stand in for a PR link. An open PR has started, so its card sits in In-Progress or a later Stage. A roll-up issue leaves the backlog when its first child starts. The checker reports a parent that stays.
- Keep the GitHub milestone, labels and assignees equal to the Project card. The checker reports a difference after either side is edited by hand.
- An approval covers one revision. GitHub keeps showing Approved after a push, so the checker names each pull request whose approval covers an earlier head until a reviewer approves the current one.
- Give dependency PRs a triage task and milestone. Use Review when human review has been requested. The maintainer reviews compatibility and CI before deciding whether to proceed. A bot update never authorizes a release.
- A clean open-item report does not establish TW-U02. Review completed tasks separately for stage history, evidence, feedback resolution, deployment where applicable and all DoD checks. Retain exceptions and the total count. Never mark a missing check complete to improve the ratio.

## Review the documents affected by the change

- **Requirements and report.** Cite the SRS or Common Requirements ID and version. Record a lecturer amendment when it changes the scope. Preserve applicable lower-tier behaviour and document explicit replacements and bonus choices. Trace each affected journey through ownership, interfaces, data and success or failure evidence. For M1, link two advantages and two limitations for each of the six required quality attributes.
- **Architecture and UX.** Keep the assessed M1 set to one backend container view, one frontend container view, two backend component views and two frontend component views. Each backend component view shows interactions with PP and an external system. CP's frontend component views show the business component and its headless component. Identify the boundary, elements, responsibilities, technologies and directed, labelled interactions. Check the rendered diagrams against the report, data ownership and deployment layout. Review responsive behaviour and loading, empty, error and interaction states where the change affects a customer journey. [C4 diagram review checklist](https://c4model.com/diagrams/checklist)
- **Data model.** Record the owning service, stable identifiers, cardinality, constraints, lifecycle and authority for each affected relationship. Explain sharding, migration or cache behaviour where it changes access to the data. Keep the logical cross-portal model consistent with the contract and the CP physical model consistent with implementation.
- **Architecture decisions.** Use an ADR for a decision that affects a boundary, interface, deployment or quality trade-off. Record context, considered options, decision, consequences, status and related issue. Link a superseding ADR when an accepted decision changes. [Decision record template](decisions/ADR-template.md) · [Michael Nygard's ADR format](https://cognitect.com/blog/2011/11/15/documenting-architecture-decisions)
- **Partner contracts.** Document the endpoint or channel, direction, protocol, ownership, auth, typed request and reply, error cases and representative JSON examples. Include correlation, idempotency, timeout and retry behaviour for relevant Kafka exchanges. Link the schema revision and verification evidence to the CP issue. Record whether the evidence exercised a live partner or a contract-compatible mock. Review compatibility with the consuming team before changing a published interface. [OpenAPI 3.1](https://spec.openapis.org/oas/v3.1.0) · [AsyncAPI 3.0](https://www.asyncapi.com/docs/reference/specification/v3.0.0)

Use relative links for files in this repository and full URLs for Project items and cross-repository material. Use the current organization name, `ISYS3462-Squad10HN`, in those URLs. Links to the earlier name redirect for now and fail if another owner claims it. Link reviewed submissions, API versions and test results to the relevant commit or run. Keep contribution evidence attributable to the actual author or reviewer. Preserve the 24-hour publication window in TW-E02.

## Release pages and changelog

Generate each component release page with [`scripts/release/notes.mjs`](../scripts/release/notes.mjs) instead of writing it by hand. The [release runbook](../scripts/release/CONTEXT.md) lists the exact steps.

- The tag `COMPONENT/vX.Y.Z` is the source of the release version, independent of `apps/web/package.json`. Pick the next number with the [version rules in the release runbook](../scripts/release/CONTEXT.md#choose-the-version) and preview it with the draft dry run before creating a tag.
- The page lists the merged pull requests that changed the component since its previous tag. The group follows the Conventional Commit type and scope in the pull request title, so write that title for the reader of the release page. `feat` is Added, `fix` is Fixed, `perf` is Changed, `revert` is Removed and `deprecate` is Deprecated. Build, chore, CI, documentation, refactoring, style and test changes form one Internal line. A `deps` or `dependencies` scope, or a Dependabot author, is Dependencies, and a `security` type or scope is Security. A `!` after the type or a `BREAKING CHANGE:` footer puts the pull request under Breaking changes, which comes first. A title without a type appears under Other changes and is never dropped.
- Write any hand note in the present tense and place it between the change list and the end of the page. Do not edit text inside a `release-notes` marker. After the image is published and attested, the [release page workflow](../.github/workflows/release-page.yml) replaces the generated `release-notes` blocks and attaches `component-release.json` to the release. That workflow runs on its own, so a failed page write never changes the result of the release run that published the image.
- The published image section is the record of what a release contains. Treat a page without it as not yet documented, and run the release page workflow again with that release's run ID instead of describing the image by hand.
- Keep [`CHANGELOG.md`](../CHANGELOG.md) current. After publishing a release, run `node scripts/release/refresh-changelog-pr.mjs --issue NUMBER` to open or update its refresh pull request. Use `node scripts/release/refresh-changelog.mjs --check` to verify the file without writing, after fetching the tags. Do not edit it by hand.

## Verification and reconciliation

The **Documentation links** PR check verifies repository-relative file paths in the README, contributor guide, `docs/` and `verification/`. Run the same check locally from the repository root.

```text
python scripts/check-doc-links.py
```

Reviewers open section anchors, private cross-repository references, GitHub diagrams and external sources for affected documents. The automated check verifies paths and cannot establish whether a diagram, API example or claim is correct.

At each stand-up and sprint review, run the read-only board check from an authenticated GitHub CLI session with access to the Project.

```text
python scripts/check-project.py
```

Review the reported items and record corrections in the issue. At sprint close, also review Done items for completed checklists and stage evidence, and record the invalid Done percentage for the milestone. Course requirement TW-U02 requires that ratio to remain strictly below 10%.
