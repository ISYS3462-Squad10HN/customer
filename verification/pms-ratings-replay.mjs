import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'

// Part 5 draft 0.1, §§2 and 4. This checks sanitized evidence offline.
const operations = {
  'PMS-API-17': ['summaries', 'PMS', 'RatingSummariesRequest', 'RatingSummaries', 'correlation'],
  'PMS-API-18': ['reviews', 'PMS', 'ReviewsRequest', 'PublicReviewPage', 'provider'],
  'PMS-API-19': ['partner-summaries', 'CP', 'PartnerRatingRequest', 'PartnerRatingSummaries', 'correlation'],
  'PMS-API-20': ['partner-reviews', 'CP', 'PartnerReviewsRequest', 'PublicReviewPage', 'provider'],
}

const syntheticAlias = /^[a-zA-Z0-9_-]{1,64}$/
const customerSquad = 'SQUAD-10'
const sourceSquads = new Set(['SQUAD-9', 'SQUAD-10'])

function checkCase(trace) {
  assert.ok(Object.hasOwn(operations, trace.operation), 'Unknown operation')
  const [topicPart, requester, requestType, replyType, keyField] = operations[trace.operation]
  const responder = requester === 'CP' ? 'PMS' : 'CP'
  // Part 5 §4.3 gives Rating Sharing one resend and the Customer Portal up to three.
  const maxAttempts = requester === 'PMS' ? 2 : 4
  const topic = 'pms.rating.' + topicPart
  assert.ok(sourceSquads.has(trace.squad), 'Unknown source/requester squad')
  assert.match(trace.provider, syntheticAlias, 'Use a synthetic provider alias')
  assert.match(trace.correlation, syntheticAlias, 'Use a synthetic correlation alias')
  assert.ok(Array.isArray(trace.events) && trace.events.length, 'Trace events are required')
  let attempt = 0
  let closed = false
  let accepted = 0
  let ignored = 0

  function matches(event, direction) {
    const request = direction === 'request'
    return event.topic === topic + (request ? '.request' : '.response')
      && event.sender === (request ? requester : responder)
      && event.type === (request ? requestType : replyType)
      && event.squad === trace.squad
      && event.correlation === trace.correlation
      && event.provider === trace.provider
      && event.key === trace[keyField]
  }

  for (const event of trace.events) {
    switch (event.kind) {
      case 'request':
        assert.ok(!closed && matches(event, 'request'), 'Request used the wrong route or closed correlation')
        assert.equal(event.replyTo, topic + '.response', 'Unexpected reply destination')
        assert.ok(attempt < maxAttempts, 'Request exceeds the draft retry budget')
        attempt++
        assert.equal(event.attempt, attempt, 'Resends must preserve correlation and advance attempt')
        break
      case 'timeout':
        assert.ok(attempt > 0 && !closed, 'Timeout requires an outstanding request')
        closed = true
        break
      case 'restart':
        assert.ok(attempt > 0, 'Restart must follow a request in this trace')
        break
      case 'reply': {
        const shouldAccept = attempt > 0 && !closed && matches(event, 'reply')
        assert.equal(event.accepted, shouldAccept, 'Invalid, late or duplicate reply was accepted, or valid reply was lost')
        if (shouldAccept) {
          accepted++
          closed = true
        } else {
          ignored++
        }
        break
      }
      default:
        assert.fail('Unknown trace event')
    }
  }
  assert.ok(closed, 'End the trace with an accepted reply or a terminal timeout')
  return { accepted, ignored }
}

export function verifyReplay(cases) {
  assert.ok(Array.isArray(cases) && cases.length, 'Expected a nonempty case array')
  // One case is a timeline for an original request, including any resend or service restart.
  const seen = new Set()
  const covered = new Set()
  let accepted = 0
  let ignored = 0
  for (const trace of cases) {
    const key = JSON.stringify([trace.operation, trace.squad, trace.correlation])
    assert.ok(!seen.has(key), 'Put all events for one logical request in one trace')
    seen.add(key)
    const result = checkCase(trace)
    if (result.accepted && trace.squad === customerSquad) covered.add(trace.operation)
    accepted += result.accepted
    ignored += result.ignored
  }
  return {
    accepted,
    ignored,
    missingOperations: Object.keys(operations).filter((operation) => !covered.has(operation)),
  }
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  try {
    assert.equal(process.argv.length, 3, 'Usage: node verification/pms-ratings-replay.mjs trace.json')
    const result = verifyReplay(JSON.parse(readFileSync(process.argv[2], 'utf8')))
    console.log(JSON.stringify(result, null, 2))
    if (result.missingOperations.length) process.exitCode = 1
  } catch (error) {
    // Assertion diagnostics can contain input-derived values. Print only fixed assertion messages.
    console.error(error.code === 'ERR_ASSERTION' ? error.message : 'Could not read a valid trace')
    process.exitCode = 1
  }
}
