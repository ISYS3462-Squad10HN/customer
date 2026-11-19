# review-service

Reviews and rating statistics bounded context — CP-owned Primary Resource (CP SRS §2.6).

- **Reviews:** created from the first day of the relevant booked stay using PP booking eligibility (CP-RATING-S01); independently entered Overall score 1–5 (CP-RATING-S02); optional feedback ≤ 1,000 words (CP-RATING-S03); Medium subcategories Service/Friendliness/Room with preset feedback options per star group (CP-RATING-M01/M02); editable; deletion preserves identity by moving the record to a separate archive (CP-RATING-S04).
- **Statistics:** CP calculates Overall and subcategory statistics including preset-option counts and percentages (CP-RATING-M03); statistics are served to PP only on-demand via correlated Kafka request/response (CP-RATING-U01) with retrieval scoped to relevant shards only (CP-RATING-U02). No real-time rating push is required.
- **Sharding:** shard key chosen and justified for review data (provider-oriented retrieval with a documented strategy for customer-authored review listing).
- **Data stores:** review shards + archive shard.
