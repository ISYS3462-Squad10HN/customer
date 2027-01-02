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

### Inbox and regional event recovery (#281, #105, #30, #25, #173)

- For transactional booking notices, use only a valid returned booking UUID. The short reference follows Trips and expands when two IDs share a suffix. Open the owned order route for a fresh read. Without a supported ID, offer Trips. An unavailable order never redirects to a different booking.
- Render authorized event details while the independent favourites lookup runs. If it fails, disable the action and retry only that read. A final 401 or 403 removes privileged content. A Standard customer returning to Favourites sees the membership explanation before any protected read.
- Retry moves focus to the named management section before the button disappears. Keep that section mounted through loading, repeated failure and recovery for both list and edit reads.
- After an uncertain create, retain the draft in the current form, disable another submission and focus Check event list. A definitive validation rejection allows correction. Do not replay writes. See [disabled controls](https://developer.mozilla.org/en-US/docs/Web/HTML/Reference/Attributes/disabled) and [alert guidance](https://www.w3.org/WAI/ARIA/apg/patterns/alert/).
- Verify with the portal tests and synthetic customer/admin responses. Exercise the saved-status retry, unavailable order, locked list and lost create reply at phone and desktop sizes with keyboard navigation. These checks leave signed Testing, real delivery and screen-reader acceptance open.

### Provider room detail branch selection (#89)

The browser build omits the detail API `branchId` by default. In a compatible
build, `VITE_PP_ROOM_DETAIL_BRANCH=true` allows it only on JP/KR room details
with a branch in the selected link. Legacy links, the room list, party query
fields, the quote payload and PMS requests do not change. An HTTP 404 is not
retried without the branch; keep checking the branch on successful detail reads.

[CP #466](https://github.com/ISYS3462-Squad10HN/customer/pull/466) is the
server-side prerequisite. [API #35](https://github.com/ISYS3462-Squad10HN/api-contract/pull/35)
merged its contract proposal and does not authorize activation. Keep the
flag unset in shared builds until compatible readers are adopted and
[paired CP–PP acceptance](../../docs/api/M2-Partner-Acceptance.md)
is recorded, including an unchanged market-scoped Provider response and a
wrong-branch 404 with one owner lookup and no quote. To roll back browser
sending, rebuild with the flag unset before rolling back compatible handlers.

### Hotel details and shared ratings (#267, #89)

A registered partner search result can open the existing hotel room-list page.
It stays a read-only catalogue: base price and listed stock are not date-specific
availability. The page and its room links retain market and original identities. Saved stay
details remain in navigation, but shared catalogue reads send only the market
and do not filter on a requested quantity. The room page can build the ordinary
Checkout link for registered markets once the Checkout owner supplies
`canStartPartnerCheckout(cityCode, owner)`. The current portal supplies no
capability, so shared listings stay read-only. The link carries the original room,
provider, market, dates, party, room count and optional branch. The owner and
quote are resolved by Checkout. A withdrawn room links back to the same search.
See the [Checkout handoff decision](https://github.com/ISYS3462-Squad10HN/customer/issues/76#issuecomment-8302421868)
for the rollout gate. The explicit PMS demo and JP/KR quote flow keep their
existing entry points.

The hotel title, listings, and eligible rating are independent of review
availability. The optional Discovery rating projection is consumed only for
registered shared markets. An absent or invalid value does not suppress a listing
or imply zero reviews. A verified empty result, partial data and unavailable
sources have distinct copy. The source timestamp is shown without recalculating
freshness against the browser clock.

The Guest reviews section has a typed, optional public reader boundary. The
standard portal installs no reader, sends no review request, and renders no
fixture or private My Reviews data. An approved reader must scope each request
and browser cursor to the selected provider, market and source. Local and partner
lists load and retry separately; comments and preset labels are plain text.
Do not wire an HTTP route until the browser contract and partner acceptance are
approved under #98 and #267. Tests inject a synthetic reader through the same
hotel route; this is not live review integration.

### Shared room photos (#89)

The room list and detail use the existing ordered `images` array. Registered
local JP/KR cities use the optional public build setting `VITE_LOCAL_ROOM_MEDIA_SCOPE`,
one JSON object with `origin` and `pathPrefix`. For example,
`{"origin":"https://local-provider.example","pathPrefix":"/api/catalogue-media/"}`
is a synthetic example, not a Testing value. Unset or invalid configuration
uses the photo fallback in a normal build. Only the explicit local demo/fixture
mode retains its built-in images and legacy `/rooms/` fixture scope. Unknown
markets do not inherit the local scope. For a
registered shared market, set the optional web build argument
`VITE_PMS_ROOM_MEDIA_ORIGINS` to a JSON object keyed by squad ID. For example,
`{"SQUAD-9":{"origin":"https://media.squad9.example","pathPrefix":"/catalogue/"}}`
shows the format with placeholder values. Record the owner-confirmed HTTPS
origin and directory path prefix together; the prefix must start and end with
a slash. An origin-only entry, missing or invalid scope leaves the room photo
fallback in place. A whole-origin scope (prefix `/`) requires explicit owner
agreement. The URL check covers the supplied URL, not browser redirects:
before enabling a scope, verify public accessibility and the final redirect
destination against the owner-approved scope. Keep unconfirmed scopes unset.
The setting does not change PMS publication, routing or booking behavior.

### Web version and release history

The footer shows a short version label and a Release history link. The public /releases page
keeps the dated records out of the navigation. For support, open Release history
and quote the version and eight-character build ID. A cached tab can show an older build.
A rollback restores the bundled record with the image. Backend components ship separately.

The release workflow supplies the published web tag, publication time (UTC) and source SHA
to Vite. It reads stable web tags and dates from GitHub Releases with the existing read
permission. No token, release body, internal links or browser request is needed in the app.
For replays, CI excludes records at or after the current publication instant before selecting
the previous nine. An empty release list stays empty. The current version always appears first.
An untagged CI build shows Web preview and a short ID. A local build without CI metadata
shows Local web build. Those builds show the curated history bundled in the source.

For customer-facing changes, add a short highlight to src/app/WebReleases.tsx, newest
first, with the confirmed tag and UTC publication date. Check the tagged changes against
the release record. Leave experimental and disabled features out. Future releases without
a highlight still show the version and date. Follow the [component tag policy](../../scripts/release/CONTEXT.md).
On the first rollout, compare the footer with the web tag, source revision and image receipt.

#### Check the first served release under #380

Use the published stable web tag, its source commit and the UTC published_at field from
GitHub Releases. Use the real origin from the deployment receipt. Do not take expected
values from the page being tested. With the same optional Playwright setup as
[the Discovery rehearsal](../../verification/discovery-rehearsal.md), run from the repository root.

```sh
node verification/web-release.cjs "$ORIGIN" "$WEB_TAG" "$SOURCE_SHA" "$PUBLISHED_AT"
```

The read-only check opens /releases directly in fresh phone and desktop contexts. It
checks the visible footer version and link, short revision and latest record, including
the displayed en-GB UTC date and its datetime attribute. It also checks duplicates,
the record limit and page width. A preview bundle cannot pass as a tagged release.

The checker allows same-origin GET and HEAD and fails if a page attempts another
method, an external request, a redirect or a WebSocket connection. Use the canonical
origin that serves /releases and its assets directly. With Playwright and Chromium
available (tested with Playwright 1.66.1), run the disposable loopback regressions.

```sh
node --test verification/web-release.test.mjs
```

Separately compare the served image digest with the release receipt. Record both
results with the exact workflow and tag under #380. A matching browser label alone
cannot prove the deployment digest.

### Discovery calendar and market copy (#91)

Home shows one featured city per enabled country. If the preferred city is not
registered, the card uses a city from that country's configured list. The
compatibility lookup for older Hanoi links does not appear as a Home shortcut.
Destination shortcuts use the existing Search route with its availability and
booking checks. Photo sources and licenses appear in
[Photo credits](public/discovery/photo-credits.html).

The date picker preserves the native dialog and its keyboard navigation. Its seven
columns need 308 CSS pixels for seven 44 px day targets; compact layouts spend
space on the targets before the dialog gutters. At narrower effective widths the
columns may shrink rather than make the whole page scroll horizontally.

With the web app on loopback port 4329 and Playwright/Chromium available as in the
[Discovery rehearsal](../../verification/discovery-rehearsal.md), run
`node verification/discovery-calendar.cjs` from the repository root. The check
uses no live API: it verifies enabled button rectangles, horizontal fit, arrow
keys and Escape/focus return at 320, 390, 768 and 1440 CSS px. It does not
replace a signed Testing or actual device check.

### Portal header polish (#233)

The header preserves the five primary destinations, route access, skip link,
focus handling and notification counts. Visible text accompanies decorative
travel icons; the active destination has a tinted surface, stronger text and a
short indicator. The compact grid keeps the source/tab order without a menu or
sticky overlay. At narrow widths the rail leaves sufficient room for the active
Account label with a reserved scrollbar; the compact layout extends to 56rem
to avoid compressing labels when the Inbox count is visible. The Inbox badge displays up to 99+ while retaining the exact
accessible count. Forced colors retain the text wordmark and current-link
border; reduced motion disables the existing sliding transition.

The layout follows the [MDN grid minmax guidance](https://developer.mozilla.org/en-US/docs/Web/CSS/Reference/Values/minmax)
and [WAI reflow technique C32](https://www.w3.org/WAI/WCAG21/Techniques/css/C32),
using the existing design tokens and native links. Run the normal web checks.
With the disposable local production preview on loopback port 4329 and the
Playwright setup in [Discovery rehearsal](../../verification/discovery-rehearsal.md),
run `node verification/portal-header.cjs` from the repository root. The browser
check uses only synthetic requests and verifies the keyboard sequence, skip
link, focus, five visible targets, reflow, current destination, forced colors,
and 123 unread Inbox updates after a 503 retry, including the 320px reserved
scrollbar and 833/897px layout transition. Also inspect desktop and phone
screenshots and browser zoom. Signed Testing and physical devices remain
separate evidence under #117; this does not change registered destinations.
