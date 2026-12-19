import assert from "node:assert/strict";
import test from "node:test";
import { verifyRatingsReplay } from "./rating-failover.mjs";

const expectedProviders = [
  { providerId: "synthetic-A", overallRatingCount: 2, overallRating: 4.5 },
  { providerId: "synthetic-B", overallRatingCount: 0, overallRating: null },
];

function scenario(id, instance) {
  const correlationId = `0194e08c-8a21-7bd0-8c15-1e33cb4d000${id}`;
  return {
    requests: [
      {
        topic: "rs.pp.cp.rating-statistics.request",
        key: "synthetic-A",
        correlationId,
        idempotencyKey: `synthetic-rating-${id}`,
        providerIds: ["synthetic-A", "synthetic-B"],
      },
    ],
    acceptedReplyCount: 1,
    acceptedReply: {
      topic: "rs.cp.pp.rating-statistics.reply",
      key: "synthetic-A",
      correlationId,
      instance,
      status: "SUCCESS",
      providers: structuredClone(expectedProviders),
    },
  };
}

function evidence() {
  const baseline = scenario(1, "primary");
  const failover = scenario(2, "standby");
  const unavailable = scenario(3, "standby");
  const recovery = scenario(4, "standby");
  failover.requests.push(structuredClone(failover.requests[0]));
  failover.primaryUnavailableBeforeResend = true;
  Object.assign(unavailable.acceptedReply, {
    status: "FAILURE",
    errorCode: "ERR_RATING_SHARD_UNAVAILABLE",
    providers: [],
  });
  return {
    expectedProviders: structuredClone(expectedProviders),
    baseline,
    failover,
    unavailable,
    recovery,
  };
}

test("accepts one correlated standby reply and distinguishes unrated from unavailable", () => {
  assert.doesNotThrow(() => verifyRatingsReplay(evidence()));
});

for (const [name, corrupt, error] of [
  [
    "changed resend correlation",
    (e) =>
      (e.failover.requests[1].correlationId =
        e.baseline.requests[0].correlationId),
    /Preserve request/,
  ],
  [
    "changed resend idempotency key",
    (e) => (e.failover.requests[1].idempotencyKey = "synthetic-rating-new"),
    /Preserve request/,
  ],
  [
    "reordered request providers",
    (e) => e.failover.requests[1].providerIds.reverse(),
    /Preserve request/,
  ],
  [
    "wrong reply key",
    (e) => (e.failover.acceptedReply.key = "synthetic-B"),
    /exactly one accepted reply/,
  ],
  [
    "duplicate acceptance",
    (e) => (e.failover.acceptedReplyCount = 2),
    /exactly one accepted reply/,
  ],
  [
    "missing proof of primary loss",
    (e) => (e.failover.primaryUnavailableBeforeResend = false),
    /primary loss/,
  ],
  [
    "reply from the original instance",
    (e) => (e.failover.acceptedReply.instance = "primary"),
    /standby/,
  ],
  [
    "unavailable shard returned a false zero",
    (e) => (e.unavailable.acceptedReply.providers = [expectedProviders[1]]),
    /no provider statistics/,
  ],
  [
    "wrong recovery counts",
    (e) => (e.recovery.acceptedReply.providers[0].overallRatingCount = 0),
    /counts and averages/,
  ],
]) {
  test(`rejects ${name}`, () => {
    const data = evidence();
    corrupt(data);
    assert.throws(() => verifyRatingsReplay(data), error);
  });
}
