# Premium and regional events rehearsal (#118)

**Presenter** Khôi · **Latest local checks** 28 December 2026 ICT · **Live run** pending

## Opening

> I’m responsible for what happens after a customer buys Premium. Commerce confirms the payment. Regional Engagement checks whether membership is active, which events the customer saved and whether a suggestion is still relevant when it arrives. I’ll show the happy path, then remove a favourite while a reply is on its way.

## Set up a safe demonstration

Use separate test profiles for an admin, a Standard customer who will buy Premium, an expired member and a second active member with no favourite. Keep profile names and payment details out of the recording. Use the approved sandbox and fixture controls. Never edit production data or a shared clock.

The admin example lets you create and edit events in six sample cities: Seoul and Tokyo, plus Hanoi, Bangkok, Paris and Berlin. These examples do not register a market or prove shared PMS suggestion routing. The actual portal limits writes to Tokyo and Seoul. Registering a shared city for Discovery does not provide a dated suggestion path. Verify shared POST and PATCH return 400 and no local PP attempt is made until the [owner route](https://github.com/ISYS3462-Squad10HN/api-contract/issues/25#issuecomment-8306260478) is agreed and tested.

The local examples share **Seoul Spring Festival**, 12–18 April 2027 in Asia/Seoul, market `KR-SEL`. The example event ID is `d2f438bd-b0ed-4a8f-bec0-2ac6e27d0003`. For the deployed immediate case, use a test event already running or inside the notification window. Record the actual generated event ID. Keep a separate later event for the timing demonstration.

## Live sequence and proof to collect

| Step | What I will show | Evidence to keep |
| --- | --- | --- |
| 1. Admin and Standard (#25, CP-EVENT-S01) | Create an event with a valid market and dates. Try the same entry as a Standard customer. | Authorized save, denied admin entry and restricted event content. |
| 2. Purchase (#24, #94, CP-SUB-S01–S02) | Show USD 100 per year. Cancel or decline first, then complete a sandbox purchase. Check status before and after Commerce confirms it. | Redacted sandbox outcome, active status and expiry. Recover a lost response without paying twice. |
| 3. Save (#105, CP-EVENT-M01) | Save one event and open Favourites. Keep a second event unsaved. | Persisted favourite, one customer and one event, still present on reload. |
| 4. Exchange (#109, CP-EVENT-M02, U01–U02) | Match the CP request to the actual PP reply by correlation and event. Show up to two ranked available providers. | Redacted timestamps, topic and correlation for both sides, plus PP confirmation. A local reply object is insufficient. |
| 5. Deliver (#111, CP-EVENT-M03, U02) | Leave the inbox open. Show one new suggestion without refreshing. Follow its search link and reload in the same city. | Screen recording with event, provider details, market and result. Check the second account receives nothing. |
| 6. Withdraw eligibility (#105, #109) | Remove the favourite before a delayed reply. Repeat with expired membership. Simulate a temporary entitlement outage separately. | No message after removal or expiry. An outage keeps the reply pending. Recovery rechecks eligibility and delivers at most once. |
| 7. Ultimo timing (#114, CP-EVENT-U03) | Compare a favourite saved early with one saved inside the window and one during the event. Change the schedule before the original job fires. | Planned time, event time zone and version, actual dispatch and suppression of the old plan. Record separately from the main flow. |

Use the [CP–PP decisions](../docs/design/CP-PP-Integration-Decisions.md) and confirm the release contract with both owners. The [request and reply channels](../docs/api/README.md) are `rs.cp.pp.event-suggestion.request` and `rs.pp.cp.event-suggestion.reply`. CP checks membership again on delivery because a valid purchase at the time of saving may have expired. The #114 policy subtracts two calendar months and one day from the local start date. For the April example the cutoff is 11 February 2027 at midnight in Seoul, or 10 February at 15:00 UTC. Show this policy separately from live scheduling.

## Repeat the 28 December checks

Use Node 26 and a clean local web configuration. From the repository root, run
`npm --prefix apps/web run dev -- --host 127.0.0.1 --port 4318 --strictPort`.
In a second terminal run `node verification/118-engagement.cjs` with Playwright
available to Node. Set `NODE_PATH` to the external node_modules folder if needed.
Set `PLAYWRIGHT_CHROMIUM_EXECUTABLE` to a compatible local browser or use
Playwright's Chromium. Stop Vite after the replay.

| Local check on the changes based on `b32447b6` | Result | Limit |
| --- | --- | --- |
| [Browser replay](118-engagement.cjs), Edge at 390 and 1440 px | Both passed. Returning to Premium made one new membership read. A restored page showed a lookup failure and recovered with Enter. The Inbox kept two providers in order, collapsed duplicate rows, resumed with the last event ID and kept the Seoul link after an empty result. The second account saw no suggestion. | Browser lifecycle events and API responses were simulated. The second account received a scripted empty list. This checks rendering only. |
| Web unit and integration tests | 1,247 passed in 80 files. Formatting, lint, coverage, type checking and build passed. | No card, callback or real session. |
| Event service | 97 tests passed. The Seoul cutoff test covers one millisecond before and after midnight, exact cutoff, removed favourite, expired Premium and an ongoing event. | Domain timing with controlled instants. |
| Notification service | 21 tests passed with disposable PostgreSQL. All nine database cases ran and coverage passed. | No external mailbox. |
| [Event to Inbox rehearsal](event-inbox/README.md) | Three tests passed using embedded Kafka and disposable PostgreSQL, including duplicate and late replies after re-saving. | Provider replies and Premium decisions were fixtures. The handoff was in process. |

## Joint acceptance record

Copy one record per scenario. Use aliases for customers, payments and correlations.
Record the signed Customer build, Provider revision, event ID and revision,
market, entitlement start and end, expected recipient, expected result, observed
result, timestamps with zone, redacted evidence link and independent reviewer.
Keep the following rows pending until the owners run them.

| Owner and scenario | Evidence required | Live result |
| --- | --- | --- |
| Khôi and Vinh, annual Premium | Confirm USD 100 for one year. A decline grants no benefit. Two devices attempting the same purchase must produce one charge. Verify activation after the signed callback, the same period after returning and reloading, and loss of access at expiry. | Pending |
| Khôi and Provider, timing and delivery | For 12 April in Seoul compare 10 February 2027 at 14:59:59.999, 15:00:00.000 and 15:00:00.001 UTC, then an ongoing event. Use isolated time controls only. Record dispatch time, correlation, ranking, names, types, logos, prices and ratings. Match the original city after following the link. | Pending |
| Khôi and Provider, recovery and isolation | Reconnect the recipient, replay the same reply and verify one item. Compare an empty city with an outage. Check a late reply after removal, re-save and expiry. Capture the other account's actual history and stream showing no delivery. | Pending |
| Phong with the sending services, mail | Keep separate mailbox evidence for activation, booking confirmation and configured expiry mail. An Inbox update cannot prove mail delivery. | Pending |

## Earlier local examples

Each browser example uses independent in-memory data. Run `npm ci` then `npm run dev` from `apps/web` at the indicated revisions. These are separate branch checks, so switching one example’s membership does not update another example.

| Revision | Example or test | Observed result |
| --- | --- | --- |
| [#141](https://github.com/ISYS3462-Squad10HN/customer/pull/141) `f25e7d1` | `/examples/regional-event-admin/` | Forbidden list, retry, invalid dates, conflicting edits, removal and creation behaved as expected. |
| [#142](https://github.com/ISYS3462-Squad10HN/customer/pull/142) `d5dca66` | `/examples/premium-checkout/` | Lost-response recovery retained the original attempt. Decline and cancellation cleared it. Simulated confirmation enabled access and exact expiry removed it. |
| [#143](https://github.com/ISYS3462-Squad10HN/customer/pull/143) `d25385b` | `/examples/regional-event-favourites/` | Save and removal, retry after a failed change and expiry during save passed. An admin without Premium could not save. |
| [#144](https://github.com/ISYS3462-Squad10HN/customer/pull/144) at `ceecfdc` | `ProviderSuggestionExchangeTest` | The original correlation survived an outage. Retry completed once, and removal before retry suppressed delivery. The event-service suite passed 46 tests. |
| [#145](https://github.com/ISYS3462-Squad10HN/customer/pull/145) at `bac9675` | `/examples/event-suggestions/` | Two, one, absent, explicitly empty and empty-inbox cases passed. Absent recommendations did not imply a confirmed lack of providers. |
| [#163](https://github.com/ISYS3462-Squad10HN/customer/pull/163) at `2b79878` | `FavouriteSuggestionScheduleTest` | Calendar cutoff, date changes and expired events passed. The event-service suite passed 28 tests. |

Chrome widths were 320, 360, 768 and 1280 pixels for admin, checkout and favourites. Inbox and the Search handoff used 320, 360 and 1280. Enter on the Inbox link opened `/search?city=Seoul&country=KR&cityCode=KR-SEL`. The test redirected only the local origin to [#198](https://github.com/ISYS3462-Squad10HN/customer/pull/198) at `039c23b`. A synthetic provider appeared on open and reload. Java checks ran through JUnit on JDK 25. Windows denied Maven cache access during compilation, so the normal verification build still needs CI.

## Handoff for M2-P01–P04

Add the deployed commit, image digest, contract revision, redacted run links, reviewer and remaining failures to the shared QA record and link it from [#118](https://github.com/ISYS3462-Squad10HN/customer/issues/118). The browser examples and Java tests do not establish sandbox activation, a real broker exchange, live inbox delivery or a deployed scheduler. Keep those open until witnessed.

## 17 December follow-up · local Inbox

From `apps/web`, run `npx vite --config examples/portal/vite.config.ts` and open `/inbox`. The preview uses a synthetic session and an in-memory change signal. It does not contact Commerce, Kafka or the Provider Portal.

1. Choose Premium. Check the loading status and one unread Seoul event. With no available providers, the city link must still work. Open its address in a fresh tab and check `cityCode=KR-SEL`, `city=Seoul` and `country=KR`.
2. Choose Offline. Focus Try again and press Enter. The error should return after loading. Choose Reconnect with duplicate and expect one article. Choose Favourite removed and expect none.
3. Choose Expires in 5 seconds. Leave the tab open. Expect Standard membership and no event details. Repeat with a background tab and check on return. The portal tests also cover an expired login after an idle guest session, a late refresh and a change of account.

Edge at 1280 and 320 CSS pixels with reduced motion showed no horizontal overflow. Keyboard retry, replay, removal, fresh-tab URL and foreground expiry passed. For the separate #117 walkthrough, use the [dialog, multi-select, Discovery and Trips checks](116-paged-results.md). Repeat on the deployed build with keyboard focus and loading announcements.

For #109 record the agreed provider rating source, ties, unrated providers and stay dates before judging the order. Confirm a joint slot with PP. Run one eligible favourite and replay the same correlated reply. Record one delivered item, then test removal and expiry before delivery. Run the two-month scheduling case separately under #114.
