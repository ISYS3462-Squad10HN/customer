import assert from "node:assert/strict";
import test from "node:test";
import { verifyRatingsReplay } from "../../verification/rating-failover.mjs";

const expectedProviders = [
  {
    providerId: "synthetic-A",
    overallRatingCount: 2,
    overallRating: 4.5,
    subcategories: [
      {
        category: "SERVICE",
        averageScore: 4.5,
        ratingCount: 2,
        presetOptions: [
          {
            starGroup: "4_5_STARS",
            optionCode: "SERVICE_FOOD_DELICIOUS",
            label: "The food is delicious",
            selectionCount: 1,
            percentage: 50,
          },
          {
            starGroup: "4_5_STARS",
            optionCode: "SERVICE_CONVENIENT",
            label: "The services are highly convenient and efficient",
            selectionCount: 1,
            percentage: 50,
          },
        ],
      },
      { category: "ROOM", averageScore: 4, ratingCount: 1, presetOptions: [] },
    ],
  },
  {
    providerId: "synthetic-B",
    overallRatingCount: 0,
    overallRating: null,
    subcategories: [],
  },
];

function scenario(id, instance) {
  const correlationId = `0194e08c-8a21-7bd0-8c15-1e33cb4d000${id}`;
  return {
    requests: [
      {
        topic: "rs.pp.cp.rating-statistics.request",
        replyTo: "rs.cp.pp.rating-statistics.reply",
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
  const allUnavailable = scenario(5, "standby");
  allUnavailable.requests.push(structuredClone(allUnavailable.requests[0]));
  allUnavailable.acceptedReplyCount = 0;
  allUnavailable.acceptedReply = null;
  allUnavailable.terminalOutcome = "UNAVAILABLE";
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
    allUnavailable,
    recovery,
  };
}

test("accepts one correlated standby reply and distinguishes unrated from unavailable", () => {
  assert.doesNotThrow(() => verifyRatingsReplay(evidence()));
});

test("accepts a standby reply after the third permitted resend", () => {
  const data = evidence();
  data.failover.requests.push(
    structuredClone(data.failover.requests[0]),
    structuredClone(data.failover.requests[0]),
  );
  assert.doesNotThrow(() => verifyRatingsReplay(data));
});

test("accepts category and preset arrays in a different order", () => {
  const data = evidence();
  const categories = data.failover.acceptedReply.providers[0].subcategories;
  categories[0].presetOptions.reverse();
  categories.reverse();
  assert.doesNotThrow(() => verifyRatingsReplay(data));
});

for (const [name, corrupt, error] of [
  [
    "a fourth resend",
    (e) =>
      e.allUnavailable.requests.push(
        ...Array.from({ length: 3 }, () =>
          structuredClone(e.allUnavailable.requests[0]),
        ),
      ),
    /one to three resends/,
  ],
  [
    "a reply accepted with all instances unavailable",
    (e) => (e.allUnavailable.acceptedReplyCount = 1),
    /All-instance loss/,
  ],
  [
    "an all-instance outage shown as success",
    (e) => (e.allUnavailable.terminalOutcome = "SUCCESS"),
    /All-instance loss/,
  ],
  [
    "idempotency key reused in a new scenario",
    (e) =>
      (e.recovery.requests[0].idempotencyKey =
        e.baseline.requests[0].idempotencyKey),
    /separate idempotency/,
  ],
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
    "changed resend reply topic",
    (e) => (e.failover.requests[1].replyTo = "rs.cp.pp.other.reply"),
    /Preserve request and reply topics/,
  ],
  [
    "a missing initial reply topic",
    (e) => delete e.baseline.requests[0].replyTo,
    /Preserve request and reply topics/,
  ],
  [
    "an omitted all-instance reply result",
    (e) => delete e.allUnavailable.acceptedReply,
    /All-instance loss/,
  ],
  [
    "the original responder under different capitalization",
    (e) => (e.failover.acceptedReply.instance = "PRIMARY"),
    /standby/,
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
    "a success reply without its subcategories",
    (e) => delete e.baseline.acceptedReply.providers[0].subcategories,
    /subcategories array/,
  ],
  [
    "a changed category average after failover",
    (e) => {
      e.failover.acceptedReply.providers[0].subcategories[0].averageScore = 4;
    },
    /category and preset statistics/,
  ],
  [
    "a changed preset percentage after recovery",
    (e) => {
      const [category] = e.recovery.acceptedReply.providers[0].subcategories;
      category.presetOptions[0].percentage = 40;
    },
    /category and preset statistics/,
  ],
  [
    "duplicated preset statistics",
    (e) => {
      const [category] = e.failover.acceptedReply.providers[0].subcategories;
      category.presetOptions.push(structuredClone(category.presetOptions[0]));
    },
    /distinct preset statistics/,
  ],
  [
    "a rated seed with no selected preset",
    (e) => (e.expectedProviders[0].subcategories[0].presetOptions = []),
    /Seed a selected preset/,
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
