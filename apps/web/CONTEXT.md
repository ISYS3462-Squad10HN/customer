# Customer Portal web app

## Inputs

- Reference: [architecture and OpenAPI ownership](../../architecture/CONTEXT.md) and [local build](../../BOOTSTRAP.md).
- Working: issue, wireframe, contract operation and success/error fixture.

## Process

1. Open [app composition](src/app/CONTEXT.md), [feature boundaries](src/features/CONTEXT.md), or [shared web code](src/shared/CONTEXT.md). Use typed HTTP adapters and discrete view states.
2. Share headless behaviour at the point a second feature needs it. Keep auth, retries, cancellations and decoding in the relevant transport boundary.
3. Follow the contract for booking and payment statuses, scoped cursors and idempotency.

## Outputs

Responsive feature code, tests and production bundle.

## Check

Run npm lint, test and build. Exercise desktop, mobile, keyboard and each applicable loading, empty, pending and recoverable error state.
