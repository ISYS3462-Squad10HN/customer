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

// Part 5 §10. The trace retains the error code and retry flag, never the message or payload.
const errorOperations = new Map([
  ['INVALID_REQUEST', Object.keys(operations)],
  ['INVALID_CURSOR', ['PMS-API-18', 'PMS-API-20']],
  ['PROVIDER_NOT_FOUND', ['PMS-API-20']],
  ['RATING_SOURCE_UNAVAILABLE', ['PMS-API-17', 'PMS-API-18', 'PMS-API-20']],
  ['RATING_UNAVAILABLE', ['PMS-API-19', 'PMS-API-20']],
])

function checkOutcome(event, operation) {
  if (event.status === 'OK') {
    assert.ok(event.errorCode === undefined && event.retryable === undefined, 'OK with error fields')
    return
  }
  assert.ok(event.status === 'ERROR' && errorOperations.get(event.errorCode)?.includes(operation),
    'Expected a documented reply outcome')
  const retryable = ['RATING_SOURCE_UNAVAILABLE', 'RATING_UNAVAILABLE'].includes(event.errorCode)
  assert.equal(event.retryable, retryable, 'Unexpected retry flag')
}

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
  let state = 'initial'
  const received = new Set()
  let retrySignals = 0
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
        assert.ok(['initial', 'waiting', 'retry'].includes(state) && matches(event, 'request'),
          'Request used the wrong route or closed correlation')
        assert.equal(event.replyTo, topic + '.response', 'Unexpected reply destination')
        assert.ok(attempt < maxAttempts, 'Request exceeds the draft retry budget')
        attempt++
        assert.equal(event.attempt, attempt, 'Resends must preserve correlation and advance attempt')
        state = 'waiting'
        break
      case 'abandon':
      case 'timeout':
        assert.ok(state === 'waiting' || state === 'retry', 'Abandonment requires an outstanding request')
        state = 'abandoned'
        break
      case 'restart':
        assert.ok(attempt > 0, 'Restart must follow a request in this trace')
        break
      case 'reply': {
        assert.match(event.messageId, syntheticAlias, 'Use a stable synthetic reply message alias')
        const shouldAccept = state === 'waiting' && matches(event, 'reply') && !received.has(event.messageId)
        assert.equal(event.accepted, shouldAccept, 'Invalid, late or duplicate reply was accepted, or valid reply was lost')
        if (shouldAccept) {
          checkOutcome(event, trace.operation)
          received.add(event.messageId)
          if (event.status === 'OK') state = 'success'
          else if (event.retryable && attempt < maxAttempts) {
            state = 'retry'
            retrySignals++
          } else state = 'error'
        } else {
          ignored++
        }
        break
      }
      default:
        assert.fail('Unknown trace event')
    }
  }
  assert.ok(['success', 'error', 'abandoned'].includes(state), 'Trace ended before a terminal outcome')
  return { state, ignored, retrySignals }
}

export function verifyReplay(cases) {
  assert.ok(Array.isArray(cases) && cases.length, 'Expected a nonempty case array')
  // One case is a timeline for an original request, including any resend or service restart.
  const seen = new Map()
  const covered = new Set()
  let accepted = 0
  let terminalErrors = 0
  let abandoned = 0
  let retrySignals = 0
  let ignored = 0
  for (const trace of cases) {
    const result = checkCase(trace)
    const previous = seen.get(trace.correlation) ?? []
    if (previous.length) {
      // The 20 requester and its relayed 18 source query share a correlation in either file order.
      const [first] = previous
      const relay = (first.operation === 'PMS-API-18' && trace.operation === 'PMS-API-20')
        || (first.operation === 'PMS-API-20' && trace.operation === 'PMS-API-18')
      assert.ok(previous.length === 1 && relay && first.squad !== trace.squad && first.provider === trace.provider,
        'Use one trace per leg and a new correlation for each independent question')
    }
    previous.push(trace)
    seen.set(trace.correlation, previous)
    if (result.state === 'success' && trace.squad === customerSquad) covered.add(trace.operation)
    if (result.state === 'abandoned') abandoned++
    else accepted++
    if (result.state === 'error') terminalErrors++
    retrySignals += result.retrySignals
    ignored += result.ignored
  }
  return {
    accepted,
    terminalErrors,
    abandoned,
    retrySignals,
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
    console.error(error instanceof assert.AssertionError ? 'Invalid replay evidence' : 'Could not read a valid trace')
    process.exitCode = 1
  }
}
