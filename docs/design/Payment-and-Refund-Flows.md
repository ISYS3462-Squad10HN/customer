# RoomScanner Ultimo payment and refund flows

Provider Portal (PP) owns pricing, inventory, reservation decisions, and the published booking outcome. Customer Portal (CP) owns the customer order, original charge, and gateway operations. PP decides each release or refund and makes no money movement itself. CP handles all money movement: it executes the customer refund and any Stripe transfer reversal on the original platform account, owns recovery of provider funds already transferred, follows up on recovery exceptions, and reports each result to PP.

The **receptionist** (lễ tân) is the hotel or accommodation provider's front-desk staff member. They sign in to the Provider Portal to review and approve pending reservations for their property. The approval triggers the transfer through CP's payment service.

This is the team's selected sandbox flow. PP SRS v1.2 §2.6.3 applies escrow in place of the Medium direct-payment and separate return-payout flow for bookings using escrow. [Provider Portal SRS v1.2](https://rmit.instructure.com/courses/181252/files/57580395?wrap=1)

## Payment and provider release

```mermaid
flowchart TD
    A["Customer submits checkout in CP"] --> B["PP quotes exact dates, quantity, and discount"]
    B --> C{"Quote valid and accepted?"}
    C -->|No| D["Show unavailable or ask customer to accept a new quote"]
    C -->|Yes| E["CP saves order and claims payment attempt"]
    E -->|Duplicate| F["Return existing order or reject changed payload"]
    E -->|New attempt| G["CP authorizes and captures the quoted amount"]
    G --> H{"Gateway outcome"}
    H -->|Declined or verified uncaptured| I["Show failure and void active authorization"]
    H -->|Pending or unknown| J["Reconcile original attempt by gateway reference"]
    J --> H
    H -->|Verified capture strictly before expiry| K["CP saves capture and queues booking create"]
    K --> L{"PP processing result"}
    L -->|Timeout or lost reply| M["Query PP by order ID and replay same command if safe"]
    M --> L
    L -->|Expired quote, mismatch, sold out, or closed order| N["PP records terminal outcome and initiates refund"]
    N --> O["Continue in refund flow"]
    L -->|Accepted| P["PP reserves all nights atomically and records pending approval"]
    P --> Q{"PP reservation decision"}
    Q -->|Still pending| P
    Q -->|Rejected or cancelled| O
    Q -->|Receptionist approves| R["PP saves approval and queues release command. CP confirms to the customer once"]
    R --> S{"CP claims release action"}
    S -->|Duplicate| T["Return stored result or continue reconciliation"]
    S -->|Cancellation already recorded in CP| O
    S -->|Current and eligible| U["CP transfers captured funds to provider"]
    U --> V{"Verified release outcome"}
    V -->|Unknown| W["Reconcile original transfer"]
    W --> V
    V -->|Succeeded or definitively failed| X["CP reports settlement to PP"]
    X --> Y{"PP applies result to current reservation"}
    Y -->|Approved and released| Z["PP publishes completion"]
    Y -->|Approved and release failed| AA["Show release failure and assess safe retry"]
    AA -->|Retry authorized and prior transfer verified absent| S
    AA -->|Cancellation authorized| O
    Y -->|Reservation already cancelled| O
    Z -->|Later eligible cancellation| O
```

- This is the local PP flow. A valid quote fixes the checkout price for its agreed validity period. Use the verified processor capture instant, not callback arrival. A capture exactly at or after expiry, or one without trusted timing evidence, does not queue a reservation. Reconcile the original attempt without a second charge or automatic refund. PMS partner orders are owner-collected under [PMS #14](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/pull/14); the local expiry rule does not define the owner's payment window. PP allocates inventory when it accepts the booking. Pending reservations have no automatic expiry.
- The customer is charged once on the Stripe Connect platform operated by CP. Provider release transfers funds to the hotel's connected account. A reversal returns funds from that connected account to the original platform balance. PP and CP exchange decisions and results through Kafka. CP holds the money, collects it while the quote is valid, and pays the hotel's bank as a separate step after check-out. [Stripe Connect charges and refunds](https://docs.stripe.com/connect/charges#refunds)
- After a timeout or lost reply, an unresolved order stays pending. Automatic retries are bounded. Exhaustion sends the case to reconciliation with an alert.

## Hotel payout accounts

A transfer needs a Stripe account that is connected to CP's platform. CP creates one per provider when the provider opens payout setup in PP.

```mermaid
sequenceDiagram
    participant H as Provider
    participant PP
    participant CP as CP Commerce
    participant S as Stripe
    H->>PP: Set up payouts
    PP->>CP: CREATE_SETUP_LINK (Kafka)
    CP->>S: Create the account once, then a setup link
    CP-->>PP: State and single-use link
    PP-->>H: Redirect
    H->>S: Bank and identity details
    S-->>PP: Return page
    PP->>CP: GET_STATUS (Kafka)
    CP->>S: Read the account
    CP-->>PP: READY, IN_REVIEW, ACTION_REQUIRED or RESTRICTED
```

- CP owns the account, its fees and any loss on it. PP stores no Stripe ID and holds no Stripe key.
- Before each transfer, CP checks that Stripe reports active transfers, active bank payouts and a manual schedule. An automatic schedule could empty the balance before check-out.
- A provider has one main country: where the business that receives the money is legally based. It is not the country of a hotel. PP sends it, and CP checks only this country. One Japanese account can therefore receive the money for a provider's hotels in Japan and South Korea.
- CP checks country eligibility only when creating an account. If a restored database lacks the mapping, CP first looks for the provider in Stripe's open and closed accounts. A closed or restricted match stays linked for operator review. If there is no match and CP cannot pay the main country, it creates no account. Customers can still book, but the hotel's share is not released.
- The account's country cannot be changed later. CP ignores a different country in a later request. If the business really moves, people review it. Commerce cannot pause one provider's payouts yet, which is tracked in [#474](https://github.com/ISYS3462-Squad10HN/customer/issues/474).

**Which countries can be paid.** Stripe allows separate charges and transfers only between certain countries, and the country of CP's own Stripe account decides which. CP reads this list from Stripe, so no code changes if CP moves to another account. We checked [Stripe's country specifications](https://docs.stripe.com/api/country_specs) in the sandbox on 29 December 2026:

| Provider's main country | Result |
| --- | --- |
| Australia | Works with our current sandbox, which is Australian |
| Japan | Only from a Japanese platform account |
| South Korea | No platform country can transfer to it |

The search catalogue covers Japan and South Korea, so this limit matters. The alternatives are:

| Option | Japan | South Korea |
| --- | --- | --- |
| Open a Japanese Stripe sandbox for CP | Expected to work with this design. Not tested yet | No |
| Charge with the hotel as merchant of record (`on_behalf_of`) | Documented by Stripe for some cross-border cases. Not tested | No |
| [Global Payouts](https://docs.stripe.com/global-payouts) | Not checked | Private preview, for US and UK businesses only |
| Use a labelled test account in a supported country as a stand-in | Demonstrates the steps, not a real payout to that country | Same |

The choice is open. Until it is made, CP answers `ERR_PAYOUT_COUNTRY_UNSUPPORTED` for both countries and creates nothing.

## Cancellation and refund

```mermaid
flowchart TD
    A["Customer requests cancellation through CP"] --> D["PP serializes decision per order"]
    B["Receptionist cancels or rejects in PP"] --> D
    C["PP terminally rejects a captured order without booking ID"] --> D
    D --> E{"PP decision"}
    E -->|Declined by policy| F["Return reason and current reservation status"]
    E -->|Duplicate| G["Return existing decision and refund status"]
    E -->|Timeout or lost result| H["Query PP status before replaying same command"]
    H -->|Safe to replay| D
    H -->|Outcome known| E
    H -->|Still unknown after retries| HH["Keep request pending and escalate for reconciliation"]
    E -->|Cancelled or rejected| I["PP closes order and releases reserved inventory once"]
    I --> J["PP authorizes the refund under one action ID"]
    J --> K["CP blocks new release attempts"]
    K --> L{"Customer charge state"}
    L -->|Capture pending or unknown| M["CP reconciles original capture"]
    M --> L
    L -->|Verified uncaptured| N["CP voids active authorization and verifies result"]
    L -->|Captured| P["CP creates or retrieves customer refund"]
    P --> W{"Customer refund result"}
    W -->|Pending or unknown| X["CP reconciles original refund"]
    X --> W
    W -->|Succeeded or definitively failed| Z["CP reports customer payment result"]
    N --> Z
    Z --> AA["PP publishes new revision and CP updates customer status"]
    W -->|Retry authorized and prior attempt verified ineffective| P
    K --> R{"Provider transfer state"}
    R -->|Verified no transfer| AB["CP reports recovery not required"]
    R -->|Transfer pending or unknown| AC["CP reconciles original transfer"]
    AC --> R
    R -->|Successful transfer and recovery due| S["CP creates or retrieves Stripe reversal"]
    S --> T{"Provider recovery result"}
    T -->|Unknown| U["CP reconciles original reversal"]
    U --> T
    T -->|Succeeded| AD["CP closes recovery and reports it to PP"]
    T -->|Definitively failed| AE["CP keeps the recovery case open and follows up"]
    AE -->|Retry authorized and prior reversal verified absent| S
    AC -->|Reconciliation exhausted| AF["CP escalates reconciliation and reports pending"]
    U -->|Reconciliation exhausted| AF
```

Once PP confirms cancellation, CP can show **Cancelled · refund pending**. CP can refund a verified capture while transfer reconciliation or provider recovery is pending. PP records the customer refund and provider recovery independently. CP reports `NOT_REQUIRED` once it verifies that no eligible transfer succeeded, `PENDING` while the transfer or reversal is unresolved, `SUCCEEDED` after a verified reversal, and `FAILED` after a definitive reversal failure. CP owns the exception until it is recovered or resolved through documented reconciliation, retrying only within PP's original refund authorization. The customer view shows the customer refund result, including Stripe pending or failure if the platform cannot fund it. [Stripe Connect charges and refunds](https://docs.stripe.com/connect/charges#refunds)

## Safety and concurrency rules

| Risk | Required control |
|---|---|
| Double charge, release, refund, or reversal | Persist each action and its attempt before the gateway call. Allow one active checkout attempt per order. Scope settlement actions by origin squad, order and action type, and give each authorized action a stable `paymentActionId`. Return the stored result for identical replays and reject changed payloads under the same key. Reuse the gateway key for an uncertain attempt. Issue a new attempt only after confirming the earlier attempt had no effect and retry is authorized. Stripe API v1 keys can be pruned after 24 hours. Retain a durable local record and reconcile against gateway references before any old replay. [Stripe idempotent requests](https://docs.stripe.com/api/idempotent_requests) · [Stripe low-level errors](https://docs.stripe.com/error-low-level) |
| Two orders compete for the last room | PP reserves capacity across all nights in one database transaction using row locks or conditional updates. Roll back every night if any night fails. The losing captured order produces one terminal rejection and one refund instruction. |
| Approval races cancellation | PP serializes reservation decisions per order and commits the decision with its outgoing Kafka message. CP claims payment actions atomically and blocks new releases once it records the cancellation. If a transfer started before CP learned of cancellation, CP reconciles it and reverses the eligible amount if it succeeded. CP can advance the customer refund independently once capture is verified. The cancelled booking stays cancelled. |
| Cancellation precedes a delayed create | After accepting cancellation, PP persists a terminal closure keyed by `originSquadId + orderId`, including when no `bookingId` exists. A delayed create cannot allocate rooms. CP treats a missing record or lost reply as inconclusive until PP returns an authoritative result. |
| Refund and reversal race or replay | CP deduplicates the refund and reversal separately. The refund uses the stable `paymentActionId`. The reversal uses that action ID plus the original transfer ID as its logical key and a separate Stripe idempotency key per attempt. CP verifies the hotel recipient, amount and currency. A full refund recovers the remaining eligible provider amount. For any approved partial refund, apply the agreed provider allocation and cap the reversal at the remaining reversible amount, counting pending and completed reversals under a lock or atomic claim. Report a cumulative settlement snapshot with a monotonically increasing `settlementRevision` so replays and out-of-order events preserve both outcomes. [Stripe transfer reversal API](https://docs.stripe.com/api/transfer_reversals/create) |
| Crash, duplicated message, or stale outcome | Save state changes and outgoing events together using a transactional outbox. Deduplicate consumed messages durably. Apply newer PP outcome revisions and reconcile gaps where needed. Validate Stripe webhook signatures and reconcile ambiguous events against the gateway object. Keep unresolved actions pending through retry exhaustion and alert for follow-up. [Stripe webhooks](https://docs.stripe.com/webhooks) |
| Unauthorized or excessive refund | Verify the requester's authorization and match the action to the original charge, order, approved amount, and currency. Count pending refunds when calculating the remaining refundable amount. Maintain separate reservation, customer refund, and provider reversal statuses. [Stripe Connect charges and refunds](https://docs.stripe.com/connect/charges#refunds) |

## Sandbox acceptance cases

| Test | Expected result |
|---|---|
| Parallel checkout retries with the same order | One successful capture, one PP reservation, and a consistent response to both attempts. |
| Two captured orders compete for the last room | One reservation succeeds. The other receives one refund. Inventory stays within capacity on every night. |
| Receptionist approval races cancellation | PP publishes one authoritative reservation state. If a transfer happened and cancellation is accepted, execute one refund and track one transfer recovery. |
| Accepted cancellation precedes a delayed create | PP keeps the order closed, inventory is never allocated, and any captured amount gets one refund. |
| Process crashes after gateway success and before local save | Recovery reconciles the existing gateway transaction and republishes the result. The original monetary effect occurs once. |
| Refund request is duplicated or a webhook arrives out of order | CP preserves the verified result and does not issue an extra refund. PP publishes the latest valid outcome. |
| Refund before provider release | CP refunds the verified charge and reports recovery `NOT_REQUIRED` after confirming that no transfer succeeded. |
| Customer refund succeeds and provider reversal fails | The customer sees the completed refund. CP reports the recovery failure to PP and keeps the case open until it is recovered. |
| Provider recovery succeeds while customer refund is pending or fails | CP closes recovery and reports it; PP records it. CP continues to reconcile or report the customer's actual refund outcome. |
| A release succeeds after the customer refund starts | CP links the late transfer to the same refund action, reverses the eligible amount once, and reports the separate recovery result. |

These scenarios define the expected sandbox behaviour for Milestone 2. The published wire contract and the CP integration design are indexed in the [integration decisions](CP-PP-Integration-Decisions.md).
