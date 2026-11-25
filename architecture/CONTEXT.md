# Architecture and contracts

## Inputs

- Reference: [M1 design](../docs/design/C4-Views.md) (merged via [PR #36](https://github.com/ISYS3462-Group10HN/customer/pull/36)) and [service boundaries #5](https://github.com/ISYS3462-Group10HN/customer/issues/5).
- Reference: [shared API contract repository](https://github.com/ISYS3462-Group10HN/api-contract). A sibling checkout named api-contract can be used for local drafts. Select the revision before tracing the operation or event.
- Working: the implementation issue and the affected OpenAPI operation, AsyncAPI channel, C4 view and model section.

## Process

1. Trace actor, browser route, gateway, use case, owner and partner.
2. Capture successful, pending, retry and failure states. Resolve contract changes with the other owner.
3. Link decisions to the code and evidence rather than copying the shared specifications.

## Outputs

Versioned architecture decision or contract change linked to the owning issue.

## Check

Compare the operation, data owner, transition, error and mode across contract, model, diagram and implementation.
