# Customer Portal implementation workflow

1. **Scope.** Follow the [assignment-first workflow](docs/M2-Agent-Workflow.md). Check the required behaviour and contract decisions before the linked issue, service owner and board.
2. **Design.** Use [architecture](architecture/CONTEXT.md) to identify the contract version, lifecycle invariant and failure cases.
3. **Build.** Follow the owning [service](services/CONTEXT.md), [web app](apps/web/CONTEXT.md) or [infrastructure](infra/CONTEXT.md) contract.
4. **Check.** Run the checks from [verification](verification/CONTEXT.md), then record the commit, mode and observed result on the issue or PR.

[Issue #32](https://github.com/ISYS3462-Squad10HN/customer/issues/32) owns the bootstrap and CI. [M2 #13](https://github.com/ISYS3462-Squad10HN/customer/issues/13) tracks implementation work. The M1 design in [docs/design](docs/design/README.md) (merged via [PR #36](https://github.com/ISYS3462-Squad10HN/customer/pull/36)) is the architecture baseline. Business flows, migrations and partner connections are introduced with their respective feature issues.

The routing and folder contracts follow [ICM Architect](https://github.com/RinDig/icm-architect). Runtime folder names match service or app names; [architecture](architecture/CONTEXT.md) maps them to the C4 names. The ordered workflow applies to individual changes. Superseded files are deleted rather than moved to an `_archive/` folder, on purpose: git keeps the history, and an archive folder would still be read by the CI planner and by agents searching the tree.

Structure check: `python -I .claude/skills/icm-architect/scripts/links.py . --skip target --skip dist --skip coverage` must report no broken links or input paths.
