# Milestone 1 interview walkthrough

Use this guide with the [design report](Design-Report.md), [C4 views](C4-Views.md), [data model](Customer-Data-Model.md) and [wireframes](UX-Wireframes.md). These are design walkthroughs. The outcomes below are acceptance checks for implementation.

| Journey | Walk through | Edge case to explain |
|---|---|---|
| Local login and sharding | Identify the UI, auth hook and service. Trace the gateway lookup to Identity, the indexed account route and the account shard. Show a Japan-resident account on shard A and a South Korea-resident account on shard B. | A Redis routing miss falls back to one indexed lookup. A valid profile change across the two countries migrates the account and preserves email and phone login. An unavailable instance opens the breaker and later recovers. |
| Search, checkout and return | Open the Tokyo or Seoul search wireframe, then trace Discovery to PP. Show the CP order, payment attempt and outbox in Commerce, and the PP reservation reference in the squad model. Start with successful sandbox payment and explain the receptionist decision. | A failed payment sends no booking. After a booking timeout, reconcile with the same order ID. A later approval makes no second charge. Show the actual return state separately from the cancellation. For bonus escrow, demonstrate a completed customer refund while PP follows up on a failed hotel transfer reversal. |
| Review and rating request | Follow PP booking eligibility into Reviews. Show separate Overall and category scores, archive on delete, and the relevant provider shard for a correlated statistics request. | Check a stay before its first day, a cancelled booking and a missing shard. Explain how an edit appears in the next request. |
| Premium event suggestion | Walk from membership purchase to the entitlement projection, event favourite, partner suggestion and the inbox. Follow the city link back to search. | Check expiry or unfavouriting before a reply. Explain a duplicate reply and how the optional two-month scheduler preserves valid results after a description edit. |
| Cross-squad listing | Show the PMS boundary on the backend container view and the source listing in the squad model. Explain how CP obtains the other squad's public listing. | Explain what CP shows if PMS is unavailable or availability is unknown. Bring the agreed two-squad contract under #31 when available. |

When discussing qualities, use the report's two advantages and two limitations for each attribute. Point to the relevant decision while explaining it. For example, show how Redis reduces routing lookups and why a directory outage still affects a cache miss. Each member should bring one contribution they can explain from requirement through design decision and verification.

Record the rehearsal and feedback under [interview issue #11](https://github.com/ISYS3462-Group10HN/customer/issues/11).
