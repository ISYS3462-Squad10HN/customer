# booking-coordination-service

Customer-facing search orchestration and booking request coordination (CP SRS §2.4, §2.7).

- **Search:** sends search terms and filters to Provider Portal and displays matching providers and room listings (CP-SEARCH-S01…S03); consumes PP multi-field full-text search with OR-combined filters (CP-SEARCH-M01); lazy loading (CP-SEARCH-M02); responsive desktop/mobile interface (CP-SEARCH-M03). Room catalogue and authoritative availability remain PP-owned.
- **Bookings:** submits booking creation data with customer and membership details (CP-BOOK-S01), enforces room quantity ≤ adults + children (CP-BOOK-S02), presents bookings in the three UI groups — Pending/Active, Not Reviewed, Past (CP-BOOK-S02); at Ultimo, booking submission and outcomes go through Kafka (CP-MONEY-U01), with the beneficiary's completion/cancellation/refund displayed per order (CP-MONEY-U02) and customer cancellations coordinated with PP (CP-MONEY-U03).
- **Data stores:** booking request/outcome records owned by CP (PP owns the authoritative reservation).
- **Communication:** Kafka request/response with PP via `partner-adapter`; correlation and resend per INT-U02/U03.
