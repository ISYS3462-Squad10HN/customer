import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { isDeepStrictEqual } from "node:util";

const maxAttempts = 4;
const categories = new Set(["SERVICE", "FRIENDLINESS", "ROOM"]);
const starGroups = new Set(["1_2_STARS", "3_STARS", "4_5_STARS"]);
const requestTopic = "rs.pp.cp.rating-statistics.request";
const replyTopic = "rs.cp.pp.rating-statistics.reply";
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

function requireEvidence(test, reason) {
  if (!test) throw new Error(reason);
}

function hasSameOrder(values, expected) {
  return (
    Array.isArray(values) &&
    values.length === expected.length &&
    expected.every((value, i) => value === values[i])
  );
}

function snapshotSubcategories(values) {
  requireEvidence(Array.isArray(values), "Record a subcategories array");
  const byCategory = new Map();
  for (const entry of values) {
    requireEvidence(
      categories.has(entry?.category) &&
        !byCategory.has(entry.category) &&
        Number.isSafeInteger(entry.ratingCount) &&
        entry.ratingCount >= 0 &&
        (entry.ratingCount === 0
          ? entry.averageScore === null
          : Number.isFinite(entry.averageScore) &&
            entry.averageScore >= 1 &&
            entry.averageScore <= 5) &&
        Array.isArray(entry.presetOptions),
      "Record valid, distinct rating subcategories",
    );
    const byOption = new Map();
    for (const option of entry.presetOptions) {
      const key = `${option?.starGroup}/${option?.optionCode}`;
      requireEvidence(
        starGroups.has(option?.starGroup) &&
          typeof option.optionCode === "string" &&
          option.optionCode.trim() &&
          typeof option.label === "string" &&
          option.label.trim() &&
          !byOption.has(key) &&
          Number.isSafeInteger(option.selectionCount) &&
          option.selectionCount >= 0 &&
          option.selectionCount <= entry.ratingCount &&
          Number.isFinite(option.percentage) &&
          option.percentage >= 0 &&
          option.percentage <= 100,
        "Record valid, distinct preset statistics",
      );
      const { label, selectionCount, percentage } = option;
      byOption.set(key, { label, selectionCount, percentage });
    }
    const { averageScore, ratingCount } = entry;
    byCategory.set(entry.category, { averageScore, ratingCount, byOption });
  }
  return byCategory;
}

export function verifyRatingsReplay(evidence) {
  const expected = evidence?.expectedProviders;
  requireEvidence(
    Array.isArray(expected) && expected.length === 2,
    "Record two expected providers",
  );
  requireEvidence(
    expected.every(
      (provider) =>
        typeof provider?.providerId === "string" &&
        provider.providerId.trim() &&
        Number.isSafeInteger(provider.overallRatingCount) &&
        provider.overallRatingCount >= 0 &&
        (provider.overallRatingCount === 0
          ? provider.overallRating === null
          : Number.isFinite(provider.overallRating) &&
            provider.overallRating >= 1 &&
            provider.overallRating <= 5),
    ),
    "Record valid expected counts and averages",
  );
  const ids = expected.map((provider) => provider.providerId);
  requireEvidence(
    ids[0] !== ids[1] &&
      expected.some((p) => p.overallRatingCount === 0) &&
      expected.some((p) => p.overallRatingCount > 0),
    "Use distinct rated and unrated providers",
  );

  const expectedBreakdowns = expected.map((provider) => {
    const breakdown = snapshotSubcategories(provider.subcategories);
    requireEvidence(
      provider.overallRatingCount === 0
        ? breakdown.size === 0
        : [...breakdown.values()].some(({ byOption }) =>
            [...byOption.values()].some((option) => option.selectionCount > 0),
          ),
      "Seed a selected preset for the rated provider and use an empty breakdown for the unrated provider",
    );
    return breakdown;
  });

  const { baseline, failover, unavailable, allUnavailable, recovery } =
    evidence;
  const scenarios = [baseline, failover, unavailable, allUnavailable, recovery];
  requireEvidence(
    scenarios.every((run) => Array.isArray(run?.requests)),
    "Record all five replay scenarios",
  );
  requireEvidence(
    scenarios.every((run) =>
      run === failover || run === allUnavailable
        ? run.requests.length >= 2 && run.requests.length <= maxAttempts
        : run.requests.length === 1,
    ),
    "Record one to three resends for outages and one request for each other scenario",
  );

  for (const run of scenarios) {
    const first = run.requests[0];
    requireEvidence(
      typeof first?.correlationId === "string" &&
        uuid.test(first.correlationId),
      "Use a sanitized UUID correlation",
    );
    requireEvidence(
      typeof first.idempotencyKey === "string" &&
        [...first.idempotencyKey].length >= 16 &&
        [...first.idempotencyKey].length <= 128,
      "Use a sanitized idempotency key within the pinned bounds",
    );
    for (const request of run.requests) {
      requireEvidence(
        request?.topic === requestTopic &&
          request.replyTo === replyTopic &&
          request.key === ids[0] &&
          request.correlationId === first.correlationId &&
          request.idempotencyKey === first.idempotencyKey &&
          hasSameOrder(request.providerIds, ids),
        "Preserve request and reply topics, keys, correlation and provider order on resend",
      );
    }
    if (run === allUnavailable) {
      requireEvidence(
        run.acceptedReplyCount === 0 &&
          run.acceptedReply === null &&
          run.terminalOutcome === "UNAVAILABLE",
        "All-instance loss must end unavailable with no accepted reply",
      );
      continue;
    }
    const reply = run.acceptedReply;
    requireEvidence(
      run.acceptedReplyCount === 1 &&
        reply?.topic === replyTopic &&
        reply.key === first.key &&
        reply.correlationId === first.correlationId,
      "Record exactly one accepted reply on the matching topic, key and correlation",
    );
    requireEvidence(
      typeof reply.instance === "string" &&
        /^[a-z0-9-]{1,32}$/i.test(reply.instance),
      "Record a synthetic responding-instance alias",
    );

    if (run === unavailable) {
      requireEvidence(
        reply.status === "FAILURE" &&
          reply.errorCode === "ERR_RATING_SHARD_UNAVAILABLE" &&
          hasSameOrder(reply.providers, []),
        "A required shard failure must return no provider statistics",
      );
    } else {
      requireEvidence(
        reply.status === "SUCCESS" &&
          reply.errorCode == null &&
          Array.isArray(reply.providers) &&
          reply.providers.length === expected.length &&
          expected.every((provider, i) => {
            const actual = reply.providers[i];
            return (
              actual?.providerId === provider.providerId &&
              actual.overallRating === provider.overallRating &&
              actual.overallRatingCount === provider.overallRatingCount
            );
          }),
        "Successful replies must preserve provider order, counts and averages",
      );
      requireEvidence(
        reply.providers.every((provider, i) =>
          isDeepStrictEqual(
            snapshotSubcategories(provider.subcategories),
            expectedBreakdowns[i],
          ),
        ),
        "Successful replies must match the expected category and preset statistics",
      );
    }
  }

  requireEvidence(
    new Set(scenarios.map((run) => run.requests[0].correlationId.toLowerCase()))
      .size === scenarios.length,
    "Use a separate correlation for each logical scenario",
  );
  requireEvidence(
    new Set(scenarios.map((run) => run.requests[0].idempotencyKey)).size ===
      scenarios.length,
    "Use a separate idempotency key for each logical scenario",
  );
  requireEvidence(
    failover.primaryUnavailableBeforeResend === true &&
      failover.acceptedReply.instance.toLowerCase() !==
        baseline.acceptedReply.instance.toLowerCase(),
    "Show primary loss and a reply from the standby",
  );
}

if (
  process.argv[1] &&
  pathToFileURL(resolve(process.argv[1])).href === import.meta.url
) {
  try {
    if (process.argv.length !== 3)
      throw new Error(
        "Usage: node verification/rating-failover.mjs <sanitized-evidence.json>",
      );
    let evidence;
    try {
      evidence = JSON.parse(readFileSync(process.argv[2], "utf8"));
    } catch {
      throw new Error("Could not read the sanitized evidence as JSON");
    }
    verifyRatingsReplay(evidence);
    process.stdout.write(
      "Ratings replay evidence matches the expected outcomes.\n",
    );
  } catch (error) {
    process.stderr.write(`${error.message}\n`);
    process.exitCode = 1;
  }
}
