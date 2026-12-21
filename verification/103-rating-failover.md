# Ratings standby replay

Related [Customer #103](https://github.com/ISYS3462-Squad10HN/customer/issues/103), [#107](https://github.com/ISYS3462-Squad10HN/customer/issues/107) and [Provider #35](https://github.com/ISYS3462-Squad10HN/provider/issues/35). Requirements are CP-RATING-U01/U02 and INT-U01–U03. Use the local PP request and reply at [AsyncAPI `c00d75c`](https://github.com/ISYS3462-Squad10HN/api-contract/blob/c00d75cceb22726cd63342dfa939ef5b5a34ce52/API%20contracts/customer-provider.asyncapi.yaml). The shared PMS ratings proposal has its own acceptance path.

## Staging run

Agree the window with the Customer deployment owner and the Provider caller. Use two Reviews instances on distinct hosts in the same configured consumer group. Verify the broker ACLs, provisioned topics, required shard availability and the mapping of two synthetic providers to their agreed shards. Seed one provider with known Overall and subcategory scores, including a selected preset in a known star band. Keep the other provider genuinely unrated. Record the CP, PP and contract revisions, tested build digests and environment.

1. Send the two-provider request. Record the initial responder alias and the aggregate values accepted by PP.
2. With required stores still available, interrupt that instance while another request is outstanding and before PP accepts a reply. Record evidence of primary loss and of the standby consuming the resend. PP must resend to the same request topic with the same reply destination, record key, correlation, idempotency key and provider order within its agreed retry bound. The standby returns the expected values. If there are duplicate or late replies, show that PP applies this correlation once.
3. Make one required shard unavailable while the listener remains running. Request the batch with a new correlation. Expect `FAILURE`, `ERR_RATING_SHARD_UNAVAILABLE` and an empty `providers` array. Check that the healthy shard result is also withheld.
4. Separately test all instances unavailable. Record the bounded PP timeout and resends, the unavailable client result, and zero accepted replies. Exercise a reply-send failure separately under #107 and record stopped-listener readiness and recovery.
5. Restore the shard and instances. Repeat the original batch under a fresh correlation, then record the expected counts and averages after recovery.

## Evidence check

Record a sanitized JSON file with `expectedProviders` and five scenarios named `baseline`, `failover`, `unavailable`, `allUnavailable` and `recovery`. Each scenario records `requests`, `acceptedReplyCount` and `acceptedReply`. For `allUnavailable`, record `terminalOutcome: "UNAVAILABLE"`, `acceptedReplyCount: 0` and `acceptedReply: null` after the requester ends the exchange. Record the first request and one to three resends for standby failover and all-instance loss, with a separate correlation and idempotency key for every logical scenario. Requests contain `topic`, `replyTo`, `key`, `correlationId`, `idempotencyKey` and ordered `providerIds`. Copy `replyTo` from each recorded request header. Accepted replies contain `topic`, `key`, `correlationId`, synthetic `instance` alias, `status`, `providers` and, for failure, `errorCode`.

Derive `expectedProviders` from the known seed records and the adopted feedback catalogue before capturing replies. Each expected and returned entry has `providerId`, `overallRatingCount`, `overallRating` and `subcategories`. A subcategory contains `category`, `averageScore`, `ratingCount` and `presetOptions`. Each preset contains `starGroup`, `optionCode`, `label`, `selectionCount` and `percentage`. Use `subcategories: []` for the unrated provider. The checker compares the breakdown and the Overall values in the baseline, standby and recovery replies. The order of categories and presets does not affect the comparison.

Set `primaryUnavailableBeforeResend` in `failover` only after observing the failed primary. Use synthetic provider IDs, instance aliases, UUID correlations and idempotency keys, with consistent substitutions across the trace. Alias comparisons ignore capitalization. The unit test builds a complete example.

```sh
node --test scripts/ci/rating-failover.test.mjs
node verification/rating-failover.mjs path/to/sanitized-evidence.json
```

The verifier compares the recorded outcomes. It does not connect to Kafka, stop services, inspect ACLs, prove the source of a trace or run the staging scenario. Keep those observations and the independent review with #103 and the wider rehearsal under #81.
