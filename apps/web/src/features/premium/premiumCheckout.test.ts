import { expect, test, vi } from 'vitest';
import { createPremiumCheckout } from './premiumCheckout';

const now = Date.parse('2026-12-12T12:00:00Z');
const confirmed = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: '2026-12-12T12:00:00Z',
  validUntil: '2027-12-12T12:00:00Z',
} as const;

function fixture() {
  let key: string | null = null;
  const request = vi
    .fn<Parameters<typeof createPremiumCheckout>[0]['request']>()
    .mockResolvedValue('pending');
  const readKey = () => key;
  const load = () =>
    createPremiumCheckout({
      request,
      readKey,
      saveKey(value) {
        key = value;
      },
    });
  return { request, readKey, load };
}

test.each(['read', 'write', 'clear'] as const)(
  'blocks a fresh payment if attempt storage fails during %s',
  (failure) => {
    const request = vi.fn();
    const flow = createPremiumCheckout({
      request,
      readKey() {
        if (failure === 'read') throw new Error('Storage unavailable');
        return failure === 'clear' ? 'prior-attempt' : null;
      },
      saveKey() {
        throw new Error('Storage unavailable');
      },
    });
    if (failure === 'clear') flow.paymentFailed('prior-attempt', 'declined');
    flow.start();
    flow.recover();
    flow.start();
    expect(flow.getSnapshot()).toBe('storage-error');
    expect(request).not.toHaveBeenCalled();
  },
);

test('replays a lost checkout response with the same key after reload', async () => {
  const { request, readKey, load } = fixture();
  const checkout = load();
  const changed = vi.fn();
  const unsubscribe = checkout.subscribe(changed);
  request.mockRejectedValueOnce(new Error('Lost response'));
  const first = checkout.start();
  expect(checkout.getSnapshot()).toBe('starting');
  checkout.start();
  await first;
  expect(checkout.getSnapshot()).toBe('unavailable');
  expect(changed).toHaveBeenCalledTimes(2);
  const key = readKey();
  expect(key).toHaveLength(36);
  unsubscribe();

  const restored = load();
  restored.start();
  restored.membershipChecked(
    { tier: 'STANDARD', status: 'ACTIVE', startedAt: null, validUntil: null },
    now,
  );
  expect(restored.getSnapshot()).toBe('unavailable');
  await restored.recover();
  expect(restored.getSnapshot()).toBe('pending');
  restored.recover();
  restored.start();
  expect(request.mock.calls).toEqual([[key], [key]]);
  restored.membershipChecked(confirmed, Date.parse(confirmed.validUntil));
  expect(readKey()).toBe(key);
  restored.membershipChecked(confirmed, now);
  expect(readKey()).toBeNull();
  expect(restored.getSnapshot()).toBe('idle');
});

test.each(['cancelled', 'declined'] as const)(
  'only a matching %s result releases the attempt',
  async (outcome) => {
    const { request, readKey, load } = fixture();
    const flow = load();
    await flow.start();
    const first = readKey()!;
    flow.paymentFailed('other-attempt', outcome);
    expect(flow.getSnapshot()).toBe('pending');
    flow.paymentFailed(first, outcome);
    expect(flow.getSnapshot()).toBe(outcome);
    request.mockResolvedValueOnce(outcome);
    await flow.start();
    expect(request.mock.calls[1]?.[0]).not.toBe(first);
    expect(flow.getSnapshot()).toBe(outcome);
    expect(readKey()).toBeNull();
  },
);

test('ignores an earlier response once Commerce has confirmed active membership', async () => {
  const { load } = fixture();
  const flow = load();
  const pending = flow.start();
  flow.membershipChecked(confirmed, now);
  await pending;
  expect(flow.getSnapshot()).toBe('idle');
});
