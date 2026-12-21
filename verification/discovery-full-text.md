# Full-text search acceptance proposal

[Customer #104](https://github.com/ISYS3462-Squad10HN/customer/issues/104) · [Provider #117](https://github.com/ISYS3462-Squad10HN/provider/issues/117) · [API #22](https://github.com/ISYS3462-Squad10HN/api-contract/issues/22)

CP-SEARCH-M01 and PP-SEARCH-M01 call for OR matching. Their example also describes a homestay offering the requested bed and service. The cases below distinguish the interpretations. The M1 bonus amendment does not remove this Medium requirement from M2. Team 19 confirmed these examples. The versioned API and PP implementation still need joint review.

## Customer reader

The default browser build keeps the control off. For a local test build set VITE_PP_FULL_TEXT=true before starting Vite. In Tokyo or Seoul, use Filters, select “Search beyond provider names” and apply. The query carries matchMode=FULL_TEXT_V1. Clear filters or uncheck the box to return to provider-name matching. Changing the mode starts a fresh page. Room links retain the search context.

The local Discovery controller routes this mode only to SearchProviders.FullText. A provider adapter must map Query.providerName to q, supply FULL_TEXT_V1 and the full stay, party, filters, cursor and limit, authenticate and correlate the PP reply, and return its unchanged mode and ordered page. A missing adapter, timeout, missing echo or incompatible reply fails closed. The existing exact reader cannot service this mode. The test adapter uses synthetic rows. No live broker is connected.

Upgrade both readers and run the cases below with PP before enabling the browser flag. Disable browser sends first on rollback. Keep the reader until in-flight requests drain.

## Proposed local behavior

Keep the existing exact route. Never broaden an empty result, remove an explicit filter, or substitute the legacy omitted-mode behavior. Offer a separate full-text action only when the new reader and producer are both available.

For that action, search normalized phrases across provider name and category, room name, type and amenities. Propose OR across the phrases in free text, with all explicitly chosen filter groups still required. A type selection matches any selected type. One available room must meet the type, all selected amenities and party constraints together. The market, stay, capacity, listing eligibility and owner never become optional. Score distinct matched phrases once per provider. PP ranks before paging, uses stable provider ID as the last tie-breaker and returns one result per provider. CP preserves that order and never filters the returned page.

## Discriminating fixture

Use an eligible Tokyo stay, one room and two adults. These are synthetic labels, not wire IDs.

| Label | Category | Room facts |
| --- | --- | --- |
| A | Homestay | Twin with Wi-Fi |
| B | Hotel | Twin without Wi-Fi, separate double with Wi-Fi |
| C | Homestay | Double without Wi-Fi |
| D | Hotel | Double without Wi-Fi |
| E | Homestay | Twin with Wi-Fi in a different city |

1. Search only the text “Single Bed Free WiFi Homestay”. Treat “Single Bed” as the twin type and “Free WiFi” as one service. Under the proposal A, B and C qualify, in that order by three, two and one matched phrases. D matches nothing. E fails the market requirement.
2. Add explicit Homestay, twin and Wi-Fi filters. Only A qualifies. With just twin and Wi-Fi selected, B still fails because the features are split across rooms. A text hit cannot overrule a stay or capacity failure.
3. Make A unavailable for the second night. With the explicit filters this gives a successful empty result. A timeout gives an unavailable result. Neither triggers a legacy query. Verify the first eligible item with page size one and reject cursor reuse after changing mode.
4. If the intended semantics are OR across explicit filters as well, identify the changed rows before enabling. Bảo owns PP ranking and seeded provider evidence. Nam owns CP request selection, cursor reset and presentation. Seek lecturer clarification if the two SRS examples do not settle the choice.

## PMS stays separate

[PMS Part 1 section 7](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/blob/bda8dc264/technical-documents/pms-contract/01-search-operations.md) already defines ANY over terms and filter values. Do not transplant the proposed local restrictions into PMS. The owner scans past withdrawals until full or exhausted. The Customer adapter rejects a short nonempty ANY page with a continuation, accepts a short terminal page and defensively skips empty advancing pages within its guard. No PMS traffic is enabled.
