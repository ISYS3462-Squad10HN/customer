# Commerce and the PMS over Kafka

Commerce books rooms owned by Squad 4 and Squad 9 through the PMS. The room's owner sets the price, collects the payment and pays any refund. Commerce holds the customer's order, sends the requests and shows what the owner decided. The messages follow PMS contract [part 1](https://github.com/RMIT-Squad-9-System-Architecture/pms-master/tree/0ebe479/technical-documents/pms-contract), part 2 and part 4 at `0ebe479`.

That contract is still marked as proposed. Keep this link off in shared environments until the squads agree on [#203](https://github.com/ISYS3462-Squad10HN/customer/issues/203).

## What is sent

| Exchange | Commerce writes | Commerce reads | If nothing comes back |
| --- | --- | --- | --- |
| Quote | `pms.booking.quote.request` | `pms.booking.quote.response` | The order becomes `QUOTE_UNANSWERED`. Sending the same request with the same key asks again. |
| Create | `pms.booking.create.request` | `pms.booking.create.response` | The order stays `OUTCOME_UNKNOWN` until an outcome arrives. |
| Cancel | `pms.booking.cancel.request` | `pms.booking.cancel.response` | The cancellation stays `REQUESTED`. Asking again sends nothing. |
| Outcome | | `pms.booking.outcome` | |

Each request is sent at most four times. An attempt waits ten seconds for its answer, then two, four and eight seconds before the next one. Every resend keeps its correlation ID and payload and gets a new message ID. A send the broker did not acknowledge counts too, because it may have arrived. After the fourth attempt a create stays `OUTCOME_UNKNOWN`, and Commerce never starts another round for it. A cancellation works the same way: it stays `REQUESTED`, however often the customer asks. If the broker was down for all four attempts, the PMS never saw it and no outcome will come. The second query under "These queries list what is still open" shows it as an `EXHAUSTED` `CANCEL`. Settle it with the PMS team. Only an unanswered price gets a new round, when the customer asks again. If the PMS answers that it does not know the order, the customer can send a new cancellation, which keeps the first request time.

Quotes use the room ID as the Kafka key. Everything else uses the order ID.

The first create must leave within three minutes of the quote's expiry, and the last resend within 3 minutes 44 seconds. A create that Commerce never tried to send in time becomes `NOT_BOOKED` with `CREATE_WINDOW_MISSED`. If the broker was down and never acknowledged it, Commerce stops at three minutes and the order stays `OUTCOME_UNKNOWN`, because the message may still have arrived. The customer can cancel such an order, and the PMS accepts that at once when it never saw a create. If the broker is down for about a minute, all four attempts can be used up. The owner then refunds the unused payment. The order itself stays `OUTCOME_UNKNOWN` until an outcome arrives or the customer cancels it. Silence never counts as a failure, because the owner may have taken the money.

## What the customer's order goes through

The `/demo/partner` endpoints keep their address. With the link on they answer at once, and the browser reads the order until it changes. `GET /demo/partner/link` answers `PMS` or `SIMULATED`, so the portal shows the page that fits the switch.

1. `POST /demo/partner` stores the order as `QUOTE_PENDING`. The browser sends Commerce the stay, the owner's squad code and the guest's name, email, phone and country. The price request to the PMS carries only the stay and the guest counts. The contact details go out with the create. If no price arrives, `POST /demo/partner/{id}/quote` asks again for the same order.
2. `POST /demo/partner/{id}/payment` returns the owner's payment page once the order is `QUOTED`. Only `checkout.stripe.com` for Squad 4 and the configured PayPal host for Squad 9 are accepted. From then on the payment shows as `UNVERIFIED`, until the owner reports something else.
3. `POST /demo/partner/{id}/payment-return` asks the owner to check the payment and create the booking. Coming back from the page proves nothing about the payment. If the customer opened the page and never came back, Commerce asks within a minute of the quote's expiry.
4. The owner's answer moves the order to `PENDING_APPROVAL`, `CONFIRMED` or `NOT_BOOKED`.
5. `POST /demo/partner/{id}/cancellation` asks the owner to cancel. It works from the moment the payment page was opened, also after the price expired. Refund news arrives with the answer or later as an outcome.

A cancellation before the create stops it for good: coming back from the payment page or the recovery job can no longer book. It is sent by order ID when the PMS booking ID is not known yet, and it always keeps the time the customer first asked.

Asking for a new price with `replacesOrderId` closes the earlier order first, so its payment can no longer start a booking. The same owner closes its earlier payment page before it answers. Another owner cannot, so Commerce refuses with `PREVIOUS_PAYMENT_OPEN` once the earlier page was opened. Only the owner's answer that nothing was paid, or a successful refund of the whole amount, ends that. A partial refund does not. If the customer does not return, Commerce asks the earlier owner to book within a minute of the expiry. That owner then books the stay, or closes the page and answers `PAYMENT_NOT_COMPLETED`. After that the customer asks for a new price without `replacesOrderId`. If Commerce was down for that whole time, the order becomes `EXPIRED` without asking the owner. Only a full refund then settles it, so a customer who never paid can go on only with a separate stay. PMS part 4 allows the switch at once and relies on a refund. Commerce follows the stricter rule of [#203](https://github.com/ISYS3462-Squad10HN/customer/issues/203).

A new price without `replacesOrderId` is a separate stay, also for the same dates. While another payment page may still take a payment, Commerce opens the next one only after the customer confirmed that they want both. `POST /demo/partner/{id}/payment` then needs `squadCode`, `amountMinor` and `currency` of exactly this price, or it answers `SEPARATE_STAY_UNCONFIRMED`. So leaving out `replacesOrderId` does not get around a refused replacement.

A page that its owner closed for a newer price does not count. Neither does a page whose owner refused the replacement with `QUOTE_MISMATCH` and the reason `PREVIOUS_ORDER_PAID`, when the next price comes from that same owner: the page was paid and takes no second payment. The earlier payment still shows as `UNVERIFIED` until its refund is reported, and for another owner the page keeps counting until the full refund.

Orders carry `paymentOpened`. Once the customer has opened the owner's payment page, the portal stops offering a new price for that order, because the money may already be on its way. It offers to cancel instead.

Only the refusal codes the contract lists for a create can end an order as `NOT_BOOKED`, and only when the reply names the order and its PMS booking ID. `NOT_CREATED` also needs the full refund to have succeeded. The one exception is an owner that never reported a refund, which the contract allows when it held no payment. The payment then stays `UNVERIFIED`, and a later refund still counts. News about a refund never changes the booking. A full refund can still be followed by a newer `REFUND_FAILED`, so an open order page keeps reading the order once a minute after a full refund. It only reads and never asks for another refund.

Orders and requests are stored before anything is sent, so a restart continues where it stopped. Two instances can run together because each request is claimed in the database. Repeated outcomes are recognised by their ID, a cancelled order never reopens, and the highest refund version wins. A price that does not match the requested stay, or does not add up, is refused.

The guest's details are erased once the owner has answered the create, or once the order can no longer become a booking.

A message Commerce cannot use goes to `<topic>.dlq`. Nothing reads those topics automatically. Fix the cause first. The PMS can replay outcomes, which also carry the final result of a create or a cancellation. It cannot replay a price, so the customer asks for a new one.

## Switch it on

The link is off by default. In `commerce-demo` a simulated partner then answers. In `commerce` nothing does. The link itself works in both profiles, but the `/demo/partner` address exists only in `commerce-demo`, so customers can order partner stays only there for now. The two sides use separate tables, so an order made on one does not appear on the other. Finish open partner stays before changing the setting, and use the same setting on every instance.

| Setting | Meaning |
| --- | --- |
| `COMMERCE_PMS_KAFKA_ENABLED=true` | Use the PMS topics for partner stays. |
| `COMMERCE_PMS_RETURN_ORIGIN` | Portal origin the owner's payment page returns to. It has no default, and Commerce refuses to start without it when the link is on. It must be `https`, or `http://localhost` for local work. |
| `COMMERCE_PMS_PAYPAL_HOST` | `www.sandbox.paypal.com` by default, or `www.paypal.com`. |

`infra/data/kafka.sh` creates the response and outcome topics, their dead-letter topics and Commerce's permissions. The PMS creates the three request topics. Commerce refuses to start if a topic it reads is missing, or if the broker connection is not `SASL_SSL` with hostname checks.

These queries list what is still open:

```sql
SELECT id, squad_code, status, cancellation FROM commerce_partner_order
WHERE status IN ('QUOTE_PENDING', 'QUOTED', 'OUTCOME_UNKNOWN', 'PENDING_APPROVAL')
   OR (status = 'CONFIRMED' AND check_out >= current_date)
   OR (cancellation = 'REQUESTED' AND status <> 'CANCELLED')
   OR refund_status IN ('PENDING', 'FAILED')
   OR (status IN ('EXPIRED', 'SUPERSEDED', 'NOT_BOOKED', 'CANCELLED') AND opened_at IS NOT NULL
       AND failure_code IS DISTINCT FROM 'PAYMENT_NOT_COMPLETED'
       AND (refund_status IS DISTINCT FROM 'SUCCEEDED'
            OR refund_amount_minor IS DISTINCT FROM amount_minor));

SELECT order_id, kind, attempt, state FROM commerce_partner_command WHERE state <> 'ANSWERED';
```

Keep recovery running while either query returns rows. A failed refund can still succeed manually. A page's age never proves that the owner closed it. If the owner settles outside the stream, record authoritative closure or full settlement against the order before retiring recovery. For any unresolved row, an exception requires a documented, owner-approved tracking and replay handoff with the order reference, responsible operator and next check.

For a disposable rollback check, mark a cancelled order and a superseded order with failed refunds. Set another opened, expired order's expiry to two days ago without recording a payment outcome. All three must remain in the first result. A full successful refund or a definitive unpaid response clears its respective funds hold. A partial refund alone does not.

`COMMERCE_CHECKOUT_ENABLED=false` refuses new prices, asking again for an unanswered one, and first visits to a payment page. A payment page that was already opened, its booking, cancellations and refunds carry on. The setting pauses every new Commerce payment, including Premium.

To roll back, set `COMMERCE_CHECKOUT_ENABLED=false` and wait until both queries are empty. Then stop every instance, set `COMMERCE_PMS_KAFKA_ENABLED=false`, and set `COMMERCE_CHECKOUT_ENABLED` back to `true`. A confirmed stay keeps the link needed until check-out. With the link off, the customer cannot see or cancel it, and the owner's messages about it are lost after seven days.

## Check it

`PmsStay.test.tsx` covers the portal's page. To see it, build the portal with `VITE_COMMERCE_DEMO=true` and open `/checkout?partner=hanoi`.

`PmsBookingFlowTest` and `PmsKafkaConfigurationTest` run in the normal build with a mocked broker.

`PmsKafkaBrokerTest` completes one stay on a real broker. Set it up as described for the [Provider Portal check](commerce-provider-kafka.md#check-it), then run `mvn -pl services/commerce-service -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PmsKafkaBrokerTest test` with the same variables. It adds a `pms-check` login, so use a throwaway broker.

It loses the first price request on purpose, restarts Commerce between the price and the payment, sends a broken outcome and a repeated one, then cancels and refunds the stay. It also checks that Commerce's login cannot write the outcome topic.

The PMS, Squad 4 and Squad 9 have not taken part in any of these checks.

## Still open

- The portal's partner page books one fixed room, the Hanoi Lotus Hotel's Lotus Double from Squad 9. Rooms that partners share through search do not lead to it yet.
- The contract says the PMS issues its booking ID with the price, but the quote answer has no field for it. Commerce keeps `pmsBookingId` if the quote carries it and otherwise learns it from a later answer. Squad 9 (Team 17) still has to confirm the field.
- The browser contract has no fields yet for the payment page or the guest's details of a partner stay. Until it does, partner stays have no address outside `commerce-demo`.
- The PMS needs its own login and permissions on our broker. `kafka.sh` does not create them.
- Commerce does not yet notify the customer about a confirmation or a failed refund, or flag a refund that stays pending for 26 hours.
- Squad 10's HTTPS return addresses for Testing, demo and production are not registered with Squad 9 (Team 17) yet. The contract only settles `localhost`.
