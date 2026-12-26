import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'
import { verifyReplay } from './pms-ratings-replay.mjs'

const operations = [
  ['PMS-API-17', 'summaries', 'PMS', 'RatingSummariesRequest', 'RatingSummaries'],
  ['PMS-API-18', 'reviews', 'PMS', 'ReviewsRequest', 'PublicReviewPage'],
  ['PMS-API-19', 'partner-summaries', 'CP', 'PartnerRatingRequest', 'PartnerRatingSummaries'],
  ['PMS-API-20', 'partner-reviews', 'CP', 'PartnerReviewsRequest', 'PublicReviewPage'],
]

function trace(index, squad = 'SQUAD-10', correlation = squad + '-case-' + (index + 17)) {
  const [operation, part, sender, requestType, replyType] = operations[index]
  const scope = { squad, provider: 'hotel-a', correlation }
  const key = index === 0 || index === 2 ? correlation : scope.provider
  const prefix = 'pms.rating.' + part
  const request = {
    ...scope, kind: 'request', topic: prefix + '.request', type: requestType,
    replyTo: prefix + '.response', sender, key, attempt: 1,
  }
  const reply = {
    ...scope, kind: 'reply', topic: prefix + '.response', type: replyType, key,
    sender: sender === 'CP' ? 'PMS' : 'CP', accepted: true, status: 'OK', messageId: 'answer-1',
  }
  return { ...scope, operation, events: [request, reply] }
}

test('covers both source and both requester operations with their own routes', () => {
  assert.deepEqual(verifyReplay(operations.map((_, index) => trace(index))),
    { accepted: 4, terminalErrors: 0, abandoned: 0, retrySignals: 0, ignored: 0, missingOperations: [] })
})

test('only Squad 10 is counted for Customer coverage on both legs', () => {
  const partner = operations.map((_, index) => trace(index, 'SQUAD-9'))
  const customer = operations.map((_, index) => trace(index))
  assert.deepEqual(verifyReplay(partner), {
    accepted: 4, terminalErrors: 0, abandoned: 0, retrySignals: 0, ignored: 0,
    missingOperations: operations.map(([operation]) => operation),
  })
  assert.deepEqual(verifyReplay([...partner, ...customer.slice(0, 2)]).missingOperations,
    ['PMS-API-19', 'PMS-API-20'])
  assert.deepEqual(verifyReplay([...partner, ...customer]),
    { accepted: 8, terminalErrors: 0, abandoned: 0, retrySignals: 0, ignored: 0, missingOperations: [] })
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

for (const [index, [operation]] of operations.entries()) {
  test(operation + ' recovers from a retryable error and ignores its redelivery after restart', () => {
    const entry = trace(index)
    const [request, ok] = entry.events
    const error = { ...ok, messageId: 'error-1', status: 'ERROR', retryable: true,
      errorCode: index === 2 ? 'RATING_UNAVAILABLE' : 'RATING_SOURCE_UNAVAILABLE' }
    entry.events = [request, error, { kind: 'restart' }, { ...request, attempt: 2 },
      { ...error, accepted: false }, ok]
    const result = verifyReplay([entry])
    assert.equal(result.retrySignals, 1)
    assert.equal(result.ignored, 1)
    assert.equal(result.accepted, 1)
    assert.ok(!result.missingOperations.includes(operation))

    entry.events = [request, error, { kind: 'abandon' }, { ...ok, accepted: false }]
    const stopped = verifyReplay([entry])
    assert.equal(stopped.abandoned, 1)
    assert.equal(stopped.accepted, 0)
    assert.ok(stopped.missingOperations.includes(operation))
  })

  test(operation + ' records an exhausted error without granting successful coverage', () => {
    const entry = trace(index)
    const [request, reply] = entry.events
    const max = index < 2 ? 2 : 4
    entry.events = Array.from({ length: max }, (_, i) => [
      { ...request, attempt: i + 1 },
      { ...reply, messageId: 'error-' + i, status: 'ERROR', retryable: true,
        errorCode: index === 2 ? 'RATING_UNAVAILABLE' : 'RATING_SOURCE_UNAVAILABLE' },
    ]).flat()
    const result = verifyReplay([entry])
    assert.equal(result.terminalErrors, 1)
    assert.equal(result.retrySignals, max - 1)
    assert.ok(result.missingOperations.includes(operation))
    entry.events.push({ ...request, attempt: max + 1 })
    assert.throws(() => verifyReplay([entry]), /closed correlation/)
  })
}

test('four terminal errors prove no successful operation and cannot be retried', () => {
  const cases = operations.map((_, i) => {
    const entry = trace(i)
    Object.assign(entry.events[1], { status: 'ERROR', errorCode: 'INVALID_REQUEST', retryable: false })
    return entry
  })
  const result = verifyReplay(cases)
  assert.equal(result.terminalErrors, 4)
  assert.deepEqual(result.missingOperations, operations.map(([operation]) => operation))
  cases[0].events.push({ ...cases[0].events[0], attempt: 2 })
  assert.throws(() => verifyReplay(cases), /closed correlation/)
})

test('a matching reply must carry a documented outcome and consistent retry flag', () => {
  for (const fields of [{ status: undefined }, { retryable: false }, { status: 'ERROR' },
    { status: 'ERROR', errorCode: 'INVALID_REQUEST', retryable: true },
    { status: 'ERROR', errorCode: 'RATING_SOURCE_UNAVAILABLE', retryable: true }]) {
    const entry = trace(2)
    Object.assign(entry.events[1], fields)
    assert.throws(() => verifyReplay([entry]))
  }
})

test('one correlation can identify only a 20/18 relay to the other squad for the same provider', () => {
  const requester = trace(3)
  const source = trace(1, 'SQUAD-9', requester.correlation)
  for (const pair of [[requester, source], [source, requester]]) {
    assert.equal(verifyReplay(pair).accepted, 2)
    assert.throws(() => verifyReplay([...pair, source]), /independent question/)
  }
  assert.throws(() => verifyReplay([requester, trace(2, requester.squad, requester.correlation)]), /independent/)
  assert.throws(() => verifyReplay([requester, trace(1, requester.squad, requester.correlation)]), /independent/)
  source.provider = 'another-provider'
  source.events.forEach(event => Object.assign(event, { key: source.provider, provider: source.provider }))
  assert.throws(() => verifyReplay([source, requester]), /independent/)
})

test('CLI failures never print input values, paths or assertion diffs', t => {
  const secret = 'SYNTHETIC-PRIVATE-SENTINEL'
  const directory = mkdtempSync(join(tmpdir(), 'ratings-replay-'))
  t.after(() => rmSync(directory, { recursive: true, force: true }))
  const path = join(directory, secret + '.json')
  const cli = fileURLToPath(new URL('./pms-ratings-replay.mjs', import.meta.url))
  const invalid = ['{' + secret]
  for (const [index, field] of [[0, 'replyTo'], [0, 'attempt'], [1, 'accepted'], [1, 'type']]) {
    const entry = trace(2)
    entry.events[index][field] = secret
    invalid.push(JSON.stringify([entry]))
  }
  for (const input of invalid) {
    writeFileSync(path, input)
    const result = spawnSync(process.execPath, [cli, path], { encoding: 'utf8' })
    assert.equal(result.status, 1)
    assert.equal(result.stdout, '')
    assert.match(result.stderr.trim(), /^(Invalid replay evidence|Could not read a valid trace)$/)
  }
})
