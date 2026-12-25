import assert from 'node:assert/strict'
import test from 'node:test'
import { verifyReplay } from './pms-ratings-replay.mjs'

const operations = [
  ['PMS-API-17', 'summaries', 'PMS', 'RatingSummariesRequest', 'RatingSummaries', 'case-17'],
  ['PMS-API-18', 'reviews', 'PMS', 'ReviewsRequest', 'PublicReviewPage', 'hotel-a'],
  ['PMS-API-19', 'partner-summaries', 'CP', 'PartnerRatingRequest', 'PartnerRatingSummaries', 'case-19'],
  ['PMS-API-20', 'partner-reviews', 'CP', 'PartnerReviewsRequest', 'PublicReviewPage', 'hotel-a'],
]

function trace(index, squad = 'SQUAD-10') {
  const [operation, part, sender, requestType, replyType, key] = operations[index]
  const scope = { squad, provider: 'hotel-a', correlation: 'case-' + (index + 17) }
  const prefix = 'pms.rating.' + part
  const request = {
    ...scope, kind: 'request', topic: prefix + '.request', type: requestType,
    replyTo: prefix + '.response', sender, key, attempt: 1,
  }
  const reply = {
    ...scope, kind: 'reply', topic: prefix + '.response', type: replyType, key,
    sender: sender === 'CP' ? 'PMS' : 'CP', accepted: true,
  }
  return { ...scope, operation, events: [request, reply] }
}

test('covers both source and both requester operations with their own routes', () => {
  assert.deepEqual(verifyReplay(operations.map((_, index) => trace(index))),
    { accepted: 4, ignored: 0, missingOperations: [] })
})

test('only Squad 10 is counted for Customer coverage on both legs', () => {
  const partner = operations.map((_, index) => trace(index, 'SQUAD-9'))
  const customer = operations.map((_, index) => trace(index))
  assert.deepEqual(verifyReplay(partner), {
    accepted: 4, ignored: 0, missingOperations: operations.map(([operation]) => operation),
  })
  assert.deepEqual(verifyReplay([...partner, ...customer.slice(0, 2)]).missingOperations,
    ['PMS-API-19', 'PMS-API-20'])
  assert.deepEqual(verifyReplay([...partner, ...customer]),
    { accepted: 8, ignored: 0, missingOperations: [] })
})

for (const [index, [operation]] of operations.entries()) {
  const maxAttempts = index < 2 ? 2 : 4
  test(operation + ' accepts its last allowed attempt and rejects one more', () => {
    const entry = trace(index)
    const [request, reply] = entry.events
    const attempts = Array.from({ length: maxAttempts }, (_, offset) =>
      ({ ...request, attempt: offset + 1 }))
    assert.equal(verifyReplay([{ ...entry, events: [...attempts, reply] }]).accepted, 1)
    assert.throws(() => verifyReplay([{ ...entry,
      events: [...attempts, { ...request, attempt: maxAttempts + 1 }, reply],
    }]), /exceeds the draft retry budget/)
  })
}

test('retains correlation across resend and accepts once even after restart', () => {
  const entry = trace(3)
  const [request, reply] = entry.events
  entry.events = [request, { ...request, attempt: 2 }, { kind: 'restart' },
    reply, { kind: 'restart' }, { ...reply, accepted: false }]
  assert.equal(verifyReplay([entry]).ignored, 1)
  entry.events.at(-1).accepted = true
  assert.throws(() => verifyReplay([entry]), /late or duplicate/)
})

test('rejects replies on the wrong topic, key, provider, squad, source, type or correlation', () => {
  for (const field of ['topic', 'key', 'provider', 'squad', 'sender', 'type', 'correlation']) {
    const entry = trace(2)
    const [request, reply] = entry.events
    entry.events = [request, { ...reply, [field]: 'wrong', accepted: false }, reply]
    assert.equal(verifyReplay([entry]).ignored, 1)
    entry.events[1].accepted = true
    assert.throws(() => verifyReplay([entry]), /Invalid/)
  }
})

test('terminal timeout and late reply cannot satisfy operation coverage', () => {
  const entry = trace(0)
  const [request, reply] = entry.events
  entry.events = [request, { kind: 'timeout' }, { ...reply, accepted: false }]
  const summary = verifyReplay([entry])
  assert.equal(summary.accepted, 0)
  assert.equal(summary.ignored, 1)
  assert.equal(summary.missingOperations.length, 4)
  entry.events[2].accepted = true
  assert.throws(() => verifyReplay([entry]), /late/)
})

test('rejects wrong reply destinations, new IDs on resend, and split timelines', () => {
  const entry = trace(1)
  const [request, reply] = entry.events
  assert.throws(() => verifyReplay([{ ...entry,
    events: [{ ...request, replyTo: 'wrong' }, reply] }]), /destination/)
  assert.throws(() => verifyReplay([{ ...entry,
    events: [request, { ...request, attempt: 2, correlation: 'new-id' }, reply] }]), /wrong route/)
  assert.throws(() => verifyReplay([entry, entry]), /one trace/)
})
