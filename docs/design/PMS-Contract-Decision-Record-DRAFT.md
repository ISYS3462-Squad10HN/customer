# Cross-squad PMS: contract decision record (draft)

Not approved. Track decisions in [#31](https://github.com/ISYS3462-Group10HN/customer/issues/31). This is separate from Squad 10's shared CP/PP data model and its internal Stripe escrow flow.

| Decision | Proposed starting point | Evidence needed to approve |
|---|---|---|
| Owners, markets, version | Squad 10: Japan and South Korea. CP lead proposed: Vinh. Squad 9 counterpart and independent reviewers: TBD. | Both parties confirm owners and a versioned canonical contract; link identical reviewed copies in both squad repos. |
| Routing | Choose between direct CP-to-PMS and PP-origin adapter routes. If both are permitted, preserve consistent authorization, reply correlation and authoritative origin ownership. | Record one interaction sequence for search and booking in each participating architecture. |
| Publication and quote | Listing key is originSquadId plus originListingId. Owning PP controls publication entitlement, inventory and final price. Do not present cache as live availability. | Show expired listing, changed quote amount/currency or sold-out case; confirm field scopes and who may call each operation. |
| Booking status and retry | Draft only: correlated command plus stable client order key; on timeout query the same order at source before resubmission. UNKNOWN keeps pending; REJECTED is distinct. | Confirm deduplication scope and retention, deadlines, backoff, terminal states, and authoritative status lookup when no booking ID exists. |
| Ratings and refunds | Share only agreed review fields/aggregates. Confirm that the collecting side refunds its own customer; do not assume partner settlement or local escrow rules apply. | Both sides approve the disclosure fields, ownership boundaries, evidence and payer-of-record path. |

## Review fixture (illustrative JSON, not an agreed wire schema)

Query after a lost booking reply. Field names, actor authorization, and channel are open for joint review. `requestId` and IDs are strings; `status` is an enum candidate; `sourceRevision` is a nonnegative integer when known.

```json
{"requestId":"q-002","originSquadId":"SQUAD-9","clientOrderId":"S10-demo-147"}
```

```json
{"requestId":"q-002","clientOrderId":"S10-demo-147","status":"UNKNOWN","sourceRevision":null}
```

Review: prove this yields one pending order, zero additional charges and no invented booking ID. Add contrasting authoritative terminal and successful replies with the partner. Document real vs mock evidence separately. Sign-off fields: Squad 9 owner/reviewer ___; Squad 10 owner/reviewer ___; agreed date ___; canonical revision ___; repo copies ___.
