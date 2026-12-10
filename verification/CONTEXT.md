# Verification

## Inputs

- Reference: [local build](../BOOTSTRAP.md) and [CI workflow](../.github/workflows/ci.yml).
- Working: changed module, commit, contract and acceptance scenario.

## Process

1. Record the expected operation and failure cases.
2. Run the owning module's tests and CI. Use the [manual PR validation](../scripts/ci/CONTEXT.md#pull-requests-and-releases) for cross-service evidence. Include the mode and contract revision when using a real partner or a mock.
3. Record evidence from the exact commit. Distinguish local/static checks from hosted and integrated runs.

## Outputs

Reproducible evidence on the relevant issue or PR.

## Check

A reviewer can reproduce the result from the documented code version, mode, input and observed outcome.
