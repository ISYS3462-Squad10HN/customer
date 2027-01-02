import { beforeEach, expect, test, vi } from 'vitest';
import { loadStripe } from '@stripe/stripe-js/pure';
import { mountCard } from './stripeCard';

vi.mock('@stripe/stripe-js/pure', () => ({ loadStripe: vi.fn() }));

const element = { mount: vi.fn(), destroy: vi.fn() };
const elements = { create: vi.fn(() => element), submit: vi.fn() };
const stripe = {
  elements: vi.fn(() => elements),
  createConfirmationToken: vi.fn(),
  handleNextAction: vi.fn(),
};
const field = {} as HTMLElement;

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(loadStripe).mockResolvedValue(stripe as never);
  elements.submit.mockResolvedValue({});
  stripe.createConfirmationToken.mockResolvedValue({
    confirmationToken: { id: 'ctoken_1' },
  });
  stripe.handleNextAction.mockResolvedValue({});
});

test('mounts a card-only Payment Element for the order amount', async () => {
  const card = await mountCard('pk_test_1', field, 207200, 'KRW');
  expect(stripe.elements).toHaveBeenCalledWith({
    mode: 'payment',
    amount: 207200,
    currency: 'krw',
    allowedPaymentMethodTypes: ['card'],
  });
  expect(element.mount).toHaveBeenCalledWith(field);
  card.destroy();
  expect(element.destroy).toHaveBeenCalled();
});

test('returns a one-time confirmation token for valid card details', async () => {
  const card = await mountCard('pk_test_1', field, 100, 'USD');
  await expect(card.token()).resolves.toBe('ctoken_1');
  expect(stripe.createConfirmationToken).toHaveBeenCalledWith({ elements });
});

test('styles hosted checkout fields and matches the checkout language', async () => {
  await mountCard('pk_test_1', field, 100, 'USD', 'checkout');
  expect(stripe.elements).toHaveBeenCalledWith(
    expect.objectContaining({
      locale: 'en',
      allowedPaymentMethodTypes: ['card'],
      appearance: expect.objectContaining({
        variables: expect.objectContaining({ colorPrimary: '#09564f' }),
      }),
    }),
  );
});

test('reports invalid card details without creating a token', async () => {
  elements.submit.mockResolvedValue({ error: { message: 'Card incomplete.' } });
  const card = await mountCard('pk_test_1', field, 100, 'USD');
  await expect(card.token()).rejects.toThrow('Card incomplete.');
  expect(stripe.createConfirmationToken).not.toHaveBeenCalled();
});

test('reports a token failure', async () => {
  stripe.createConfirmationToken.mockResolvedValue({ error: {} });
  const card = await mountCard('pk_test_1', field, 100, 'USD');
  await expect(card.token()).rejects.toThrow('Check your card details.');
});

test('runs the bank check and reports when it fails', async () => {
  const card = await mountCard('pk_test_1', field, 100, 'USD');
  await card.challenge('pi_secret');
  expect(stripe.handleNextAction).toHaveBeenCalledWith({
    clientSecret: 'pi_secret',
  });
  stripe.handleNextAction.mockResolvedValue({ error: {} });
  await expect(card.challenge('pi_secret')).rejects.toThrow(
    'The bank check was not completed.',
  );
});

test('fails clearly when Stripe.js cannot load', async () => {
  vi.mocked(loadStripe).mockResolvedValue(null);
  await expect(mountCard('pk_test_1', field, 100, 'USD')).rejects.toThrow();
});
