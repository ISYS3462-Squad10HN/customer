# M2 Customer Portal pages and UX evidence

This is a proposed browser design and ownership map for Team 19. It extends the reviewed [M1 wireframes](UX-Wireframes.md) and uses the [M2 architecture](M2-C4-Views.md). Paths below are frontend design proposals. API operations, role rules and partner behavior follow the [pinned CP browser contract](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-portal.openapi.yaml), the contract updates tracked in #98, and the owning issues.

The [partner discovery and booking rules](M2-PMS-Integration.md) apply to shared listings. The payment and checkout controls below describe local bookings. Partner payment and signed-in Trips recovery remain gated.

## Who owns the homepage?

**Nam owns the search-first homepage and Discovery** under [#91](https://github.com/ISYS3462-Squad10HN/customer/issues/91), including the homepage search controls, validation, responsive layout and transition to results. **Khôi owns the shared app layout and responsive navigation** under [#173](https://github.com/ISYS3462-Squad10HN/customer/issues/173). He mounts Nam’s Home and Search views in it. **Phong owns session and account behavior.** The homepage at `/` leads to Discovery without losing city and stay criteria. For the 20 December local demo, trace Home to Search, room detail, checkout and the same order in Trips.

On desktop, put Search, Trips, Events, Inbox and Account in the shared header. Use the same destinations at narrow widths, with a mobile layout that keeps focus visible and labels usable. Put Profile, Premium and My reviews in Account. Expose Admin events for the authorized role. Preserve allowed destinations around sign-in and state when recovering a previous page.

## Page and screen inventory

A screen can share a route with other states, or use the same component as a create/edit view. The booking order is a single reviewable destination. Payment, reservation, cancellation and refund are distinct information on that destination.

| Surface | Proposed browser location or placement | Owner and task | Review states or handoff |
| --- | --- | --- | --- |
| Home | `/` | Nam, [#91](https://github.com/ISYS3462-Squad10HN/customer/issues/91); Khôi wires the route under [#173](https://github.com/ISYS3462-Squad10HN/customer/issues/173) | Responsive search-first view, early validation, validated criteria passed to results, signed-in and signed-out header from the shared layout |
| Shared page layout and route recovery | All routes and unmatched link | Khôi, [#173](https://github.com/ISYS3462-Squad10HN/customer/issues/173); Phong supplies session | Responsive header and mobile navigation, active destination, missing page, protected-route return and forbidden state |
| Sign in | `/sign-in` | Phong, [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19), [#77](https://github.com/ISYS3462-Squad10HN/customer/issues/77), [#82](https://github.com/ISYS3462-Squad10HN/customer/issues/82) | Email or phone, incorrect credentials, inactive, locked, dependency outage, sign out/session expiry |
| Register | `/register` | Phong, [#18](https://github.com/ISYS3462-Squad10HN/customer/issues/18) | Required SRS fields and optional passport, country independent of phone code, validation, email activation next step |
| Activate account | `/activate` | Phong, [#18](https://github.com/ISYS3462-Squad10HN/customer/issues/18) | Pending, valid, expired/used token, return to sign-in |
| Recover password and set new password | `/forgot-password`, `/reset-password` | Phong, [#19](https://github.com/ISYS3462-Squad10HN/customer/issues/19) | Generic acknowledgement, valid/expired reset, validation, back to sign-in |
| SSO handoff and profile completion | Sign-in handoff and `/sign-in/complete`, subject to the agreed callback | Phong, [#20](https://github.com/ISYS3462-Squad10HN/customer/issues/20) | Accepted, denied, missing required fields, session returned, no local-password setup for SSO |
| Account and Profile | Account navigation and `/account/profile` | Phong, [#21](https://github.com/ISYS3462-Squad10HN/customer/issues/21), [#97](https://github.com/ISYS3462-Squad10HN/customer/issues/97), [#102](https://github.com/ISYS3462-Squad10HN/customer/issues/102); Khôi owns the shared navigation | View/edit permitted fields, avatar, validation, save failure and migration/re-login outcome |
| Search and provider results | `/search` | Nam, [#91](https://github.com/ISYS3462-Squad10HN/customer/issues/91), [#104](https://github.com/ISYS3462-Squad10HN/customer/issues/104); shared #116 | City, room/provider type, keyword and at least four amenity choices. Partner ANY includes branch name and address within the selected city. Show each returned branch separately. Preserve loading, empty, unavailable and accessible paging states. |
| Provider rooms | `/providers/:providerId/rooms?cityCode=<code>` | Nam, [#89](https://github.com/ISYS3462-Squad10HN/customer/issues/89) | Resolve the market from a fresh link. Preserve stay criteria and optional partner `branchId` on every page. Display each room’s branch name and address. Distinguish unavailable catalogue from no rooms. |
| Room detail | `/providers/:providerId/rooms/:roomId?cityCode=<code>` | Nam, [#89](https://github.com/ISYS3462-Squad10HN/customer/issues/89), [#92](https://github.com/ISYS3462-Squad10HN/customer/issues/92) | Resolve the room in its market without prior search. Check the branch from the link against the returned room. Show the original branch name and address, base price, listed quantity and supplied amenities. Missing or disallowed photos must leave the address visible. Only local rooms can proceed to checkout. |
| Checkout | `/checkout` | Vinh proposed, Khôi design, [#174](https://github.com/ISYS3462-Squad10HN/customer/issues/174), [#83](https://github.com/ISYS3462-Squad10HN/customer/issues/83), [#96](https://github.com/ISYS3462-Squad10HN/customer/issues/96) | Party and room counts, exact quote/currency/discount, expiry or changed quote, sandbox payment, verified failure, original-attempt recovery |
| Payment return and booking handoff | Checkout recovery state → `/trips/:bookingId` when known | Vinh proposed, Hùng owns destination, [#174](https://github.com/ISYS3462-Squad10HN/customer/issues/174), [#99](https://github.com/ISYS3462-Squad10HN/customer/issues/99) | Check the original attempt during uncertain capture or dispatch. Keep a second charge unavailable. A redirect or processing response alone is insufficient for success. |
| Trips | `/trips` | Hùng, [#99](https://github.com/ISYS3462-Squad10HN/customer/issues/99); Khôi shared #116 | Pending and Active, Not Reviewed and Past; mobile and desktop; empty and retry. Fresh-session unresolved discovery depends on the agreed contract. |
| Order detail and cancellation | `/trips/:bookingId` and its cancel confirmation | Hùng, [#99](https://github.com/ISYS3462-Squad10HN/customer/issues/99), [#86](https://github.com/ISYS3462-Squad10HN/customer/issues/86); Vinh owns backend #93/#78 | Owned lookup; reservation, capture and refund state; ineligible, submitted, provider decision, refunded or failed |
| My reviews | `/account/reviews` | Hùng, [#88](https://github.com/ISYS3462-Squad10HN/customer/issues/88), [#100](https://github.com/ISYS3462-Squad10HN/customer/issues/100) | List and open owned active reviews, empty and unavailable, update or archive |
| Write/view/edit review | Eligible Trips entry and owned review detail/editor | Hùng, [#88](https://github.com/ISYS3462-Squad10HN/customer/issues/88), [#100](https://github.com/ISYS3462-Squad10HN/customer/issues/100) | First eligible day from PP, independent Overall, category scores and applicable presets, comment validation and archive confirmation |
| Premium | `/account/premium` | Khôi, [#94](https://github.com/ISYS3462-Squad10HN/customer/issues/94); Vinh entitlement #90 | USD 100 annual purchase, Standard, pending, declined/cancelled, active period and expiry. Server confirmation enables entitlement. |
| Events | `/events` | Khôi, [#105](https://github.com/ISYS3462-Squad10HN/customer/issues/105) and [#25](https://github.com/ISYS3462-Squad10HN/customer/issues/25) | Locked, loading, empty, failed or active list. Show event content according to the pinned role/entitlement rules. |
| Event detail | `/events/:eventId` | Khôi, [#105](https://github.com/ISYS3462-Squad10HN/customer/issues/105) | Eligible, locked or missing; saving, saved, remove, retry and eligibility change |
| Favourites | `/events/favourites` | Khôi, [#105](https://github.com/ISYS3462-Squad10HN/customer/issues/105) | Empty/loading, per-event state, removal or event deletion, expired membership |
| Inbox and suggestion detail | `/inbox`; expand an item or use an owned notification link | Khôi, [#111](https://github.com/ISYS3462-Squad10HN/customer/issues/111), [#109](https://github.com/ISYS3462-Squad10HN/customer/issues/109), [#114](https://github.com/ISYS3462-Squad10HN/customer/issues/114) | Event context and zero/one/two available providers, retained items on reconnect, deduplication, city search link. Booking updates have separate eligibility. |
| Admin events list | `/admin/events` | Khôi, [#25](https://github.com/ISYS3462-Squad10HN/customer/issues/25) | Role-gated list, empty, fetch/retry, create, edit, remove |
| Admin event editor and removal | `/admin/events/new`, `/admin/events/:eventId/edit`, removal dialog | Khôi, [#25](https://github.com/ISYS3462-Squad10HN/customer/issues/25) | Same editor for create/edit, market/date validation, stale or removed event, confirmation, schedule impact |

For proposed [public partner reviews](M2-PMS-Integration.md#public-review-item-proposed-by-team-18-m7a), show the independent overall rating and only the category scores present. Leave absent scores blank. Display only public review content, with no local preset codes or guest contacts. This is separate from the signed-in customer's review editor.

Provider Portal statistics requests, Kafka exchanges, PMS owner routing, mail delivery, refunds, and optional payout have owning service and evidence issues. They surface through the relevant customer screens. Keep operational workflows with their service owners and display customer-visible outcomes in the associated screens.

### Discovery links and browser checks

Nam owns one typed URL parser in [#91](https://github.com/ISYS3462-Squad10HN/customer/issues/91) for submitted Discovery criteria. In #173, the shared shell passes the original URL to the view. Use the provider and room IDs exactly as returned by the API. Track the local wire format in [API #11](https://github.com/ISYS3462-Squad10HN/api-contract/issues/11).

- Use these Tokyo paths from the [pinned contract example](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-portal.openapi.yaml#L401-L447). Open each in a fresh tab with empty browser state and check that it resolves to Asakusa Sakura Homestay and the selected room, respectively.

  ```text
  /providers/01a1f640-bc00-7cf6-bcad-121d5cd73070/rooms?cityCode=JP-TYO
  /providers/01a1f640-bc00-7cf6-bcad-121d5cd73070/rooms/01a1f640-bc00-7f6d-ae9a-0c2ace5710e9?cityCode=JP-TYO
  ```
- Start a search with dates, party size, room count and applied filters. Open the provider and room, go Back, and reload. Verify that the original stay criteria and filters remain intact and the market is consistent through both links.
- Try a missing or unknown city code and a valid code for the wrong market. Show the corresponding validation or not-found state with a way back to Search. Use only the specified market and owning source.

Record desktop/mobile, keyboard and deployed reload checks in [#91](https://github.com/ISYS3462-Squad10HN/customer/issues/91), [#173](https://github.com/ISYS3462-Squad10HN/customer/issues/173), and [#117](https://github.com/ISYS3462-Squad10HN/customer/issues/117). Fresh-session/shared-market evidence belongs in [#40](https://github.com/ISYS3462-Squad10HN/customer/issues/40) and [#92](https://github.com/ISYS3462-Squad10HN/customer/issues/92).

## Wireframes for the new handoffs

Nam owns the Home sketch and its mobile search interactions. Khôi owns the responsive header and route composition shown around it.

```text
DESKTOP HOME
RoomScanner   Search · Trips · Events · Inbox · Account
Find a stay
[City/market] [Dates] [Guests/rooms] [Search stays]
Validation beside the relevant field
↓ Discovery results use the same submitted criteria

MOBILE HOME
RoomScanner
Search · Trips · Events · Inbox · Account
Find a stay
[City/market]
[Dates]
[Guests/rooms]
[Search stays]
```

```text
DESKTOP CHECKOUT                      MOBILE CHECKOUT
Room and stay summary | Exact quote   Room and stay summary
Adults / children     | Discount      Adults / children / rooms
Rooms                 | Total + code  Discount · total + currency
Field feedback        | Quote expiry  Quote expiry
[Payment fields]                      [Payment fields]
[Pay and request booking]             [Pay and request booking]

CHANGED PRICE      Previous total → Revised total → Accept exact quote or return
UNKNOWN PAYMENT    Checking this order → Continue checking existing attempt
KNOWN ORDER        Reservation outcome and payment outcome → Open in Trips
```

Use the [M1 desktop/mobile sketches](UX-Wireframes.md) for search, details handoff, checkout and recovery. Review the Events flow as Premium → list/detail → Favourite → Inbox suggestion → city Search. Have each feature owner add missing state sketches to their issue or PR alongside browser evidence.

## Assessment trace and evidence

- **UX/UI Implementation (6 points).** Implement the applicable Simplex, Medium and Ultimo behavior. Use the page map and [SRS coverage matrix](Requirements-Coverage.md) to select testable workflows, appropriate navigation and interaction patterns, and desktop/mobile cases. The Excellent rubric expects more than seven Nielsen heuristics or justified trade-offs. The table below lists candidate evidence.
- **Architecture Design (7 points).** Keep route composition in `apps/web/src/app`. Views render and handle the interaction surface, hooks coordinate behavior, service adapters encapsulate HTTP, and shared stores, when used, stay separate. Align the final implemented component diagram with the reviewed M1/M2 architecture. Show two common headless elements (dialog and multi-select, #115/#136) and two business consumers (Discovery results and Trips, #116/#91/#99) with distinct presentations. Map FE-L01–L05, FE-M01–M03 and FE-U01–U02 to files and actual browser checks.
- **Backend, API Integration and Deployment.** Use #13 for service coverage, #98 for pinned API examples, #81 for the real PP/PMS evidence, and #75/#84/#117 for deployment. Verify browser routes on direct links and reload through the deployed gateway. Mark mocks and partner responses explicitly. Record the deployed revision and prove owned-resource and entitlement boundaries in the API as well as the UI.
- **Teamwork, Presentation and Submission.** Each person contributes UX/UI design or substantial review, reporting, and development. Record design/data-model or architecture contribution when revised. In #106 link the actual review and feedback, and in #87 check the final diagrams, code, initial data, GitHub contribution statistics and both teams’ declarations. Use #81 for clean-environment seed data and #87/#118 for rehearsals. The Canvas due date is 13 January 2027 at 18:00 ICT.

| Nielsen heuristic | Example to capture in the running app |
| --- | --- |
| Visibility of system status | Show search loading and separate payment capture, provider decision and refund labels. |
| Match between system and real world | Show local event/stay dates, currency and human-readable booking terms. |
| User control and freedom | Preserve filters on back; let customers decline a revised quote or close a cancellation dialog. |
| Consistency and standards | Keep nav order, page headings, dialog keyboard behavior and reusable field/button styles consistent. |
| Error prevention | Validate traveller/room counts, require acceptance of changed total, suppress double submission. |
| Recognition rather than recall | Show chosen dates, provider, room and filters at each handoff. |
| Flexibility and efficiency | Keep Load more keyboard operable and retain a working direct room/order link. |
| Aesthetic and minimalist design | Give mobile pages one clear primary action and put secondary details in the relevant view. |
| Recognize, diagnose and recover from errors | Distinguish empty, unavailable and expired states and offer the correct recovery action. |
| Help and documentation | Give contextual next steps for activation, uncertain payment and locked events. |

For each page, attach the issue and PR, a narrow mobile and desktop walkthrough, the applicable requirement IDs, a keyboard run, and a relevant failure case. Link tested commit, test inputs and outcome. #117 owns the cross-route browser evidence with feature owners supplying their flows. A wireframe or an open PR is design evidence. Record deployed verification separately.

## Sources

- [Canvas M2 assignment and rubric](https://rmit.instructure.com/courses/181252/assignments/1300957)
- [Customer Portal SRS v1.2](https://rmit.instructure.com/courses/181252/files/57580397?wrap=1)
- [Common Requirements v1.1](https://rmit.instructure.com/courses/181252/files/57580408?wrap=1)
- [Current sprint plan](https://github.com/orgs/ISYS3462-Squad10HN/projects/4/views/4)
- [Frontend implementation checklist](../M2-Web-Standard.md)
