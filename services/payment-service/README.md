# payment-service

Payments and Premium membership bounded context (CP SRS §2.5, §2.7).

- **Escrow flow (Ultimo):** third-party sandbox implementation of authorize, capture, release/transfer, payout, refund (CP-MONEY-U01/U04, PP-MONEY-U01). Customer authorization and capture complete before the transaction is available for beneficiary review; failed/incomplete captures never appear as paid; held funds release to the provider on receptionist approval without a second charge; cancellation returns held funds with the actual outcome reported.
- **Premium membership:** USD 100/year purchase through the payment sandbox (CP-SUB-S01), active period persisted and entitlement expiring annually (CP-SUB-S02). Distinct from the provider's USD 200/year PMS subscription owned by PP.
- **Failure handling:** failed transactions reported with the exact error cause (CP-MONEY-M01); payment failure treated separately from booking failure with retry/reconciliation/cancellation policy documented in the API contract.
- **Data stores:** payment orders, escrow state, subscription periods; idempotency keys for capture/release/refund operations.
- **Communication:** Kafka with `booking-coordination-service` and `partner-adapter`; REST/SDK toward the payment gateway.
