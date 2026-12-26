# Customer Portal web app

C4: [Single-page app container](../../docs/design/M2-C4-Views.md#frontend-container-diagram), opened in the [Room Discovery](../../docs/design/M2-C4-Views.md#frontend-1-room-discovery-business-component) and [headless paged results](../../docs/design/M2-C4-Views.md#frontend-2-headless-paged-results) component views. External systems: Stripe hosted fields, Google sign-in, partner image hosts.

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

### Web version and release history

The footer shows a short version label and a Release history link. The public /releases page
keeps the dated records out of the navigation. For support, open Release history
and quote the version and eight-character build ID. A cached tab can show an older build.
A rollback restores the bundled record with the image. Backend components ship separately.

A release does not build the app, so CI no longer supplies release data to Vite. The next
paragraph describes that input until runtime release data replaces it (issue 300).

The release workflow supplied the published web tag, publication time (UTC) and source SHA
to Vite. It read stable web tags and dates from GitHub Releases with the existing read
permission. No token, release body, internal links or browser request is needed in the app.
For replays, CI excluded records at or after the current publication instant before selecting
the previous nine. An empty release list stays empty. The current version always appears first.
A CI build without release data, including every image released since issue 300, shows Build
and its short ID. A local build without CI metadata shows Local web build. Those builds show the curated history bundled in the source.

For customer-facing changes, add a short highlight to src/app/WebReleases.tsx, newest
first, with the confirmed tag and UTC publication date. Check the tagged changes against
the release record. Leave experimental and disabled features out. Future releases without
a highlight still show the version and date. Follow the [component tag policy](../../scripts/release/CONTEXT.md).
On the first rollout, compare the footer with the web tag, source revision and image receipt.
