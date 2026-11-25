# Customer Portal implementation workflow

1. **Scope.** Read the linked issue and identify the actor, required behaviour and owning service.
2. **Design.** Use [architecture](architecture/CONTEXT.md) to identify the contract version, lifecycle invariant and failure cases.
3. **Build.** Follow the owning [service](services/CONTEXT.md), [web app](apps/web/CONTEXT.md) or [infrastructure](infra/CONTEXT.md) contract.
4. **Check.** Run the checks from [verification](verification/CONTEXT.md), then record the commit, mode and observed result on the issue or PR.

[Issue #32](https://github.com/ISYS3462-Group10HN/customer/issues/32) owns the bootstrap and CI. [M2 #13](https://github.com/ISYS3462-Group10HN/customer/issues/13) tracks implementation work. The M1 design in [docs/design](docs/design/README.md) (merged via [PR #36](https://github.com/ISYS3462-Group10HN/customer/pull/36)) is the architecture baseline. Business flows, migrations and partner connections are introduced with their respective feature issues.

The routing and folder contracts follow [ICM Architect](https://github.com/RinDig/icm-architect). Runtime folder names match service or app names. The ordered workflow applies to individual changes.
