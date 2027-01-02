import type { Stripe, StripeElementsOptionsMode } from '@stripe/stripe-js';
import { loadStripe } from '@stripe/stripe-js/pure';

const checkoutPresentation = {
  locale: 'en',
  appearance: {
    theme: 'stripe',
    variables: {
      colorPrimary: '#09564f',
      colorText: '#132f32',
      colorTextSecondary: '#516669',
      colorBackground: '#ffffff',
      fontFamily: 'system-ui, sans-serif',
      fontSizeBase: '16px',
      borderRadius: '12px',
      spacingUnit: '4px',
    },
    rules: {
      '.Input': { borderColor: '#93aaa6', boxShadow: 'none' },
      '.Label': { fontWeight: '600' },
    },
  },
} satisfies Pick<StripeElementsOptionsMode, 'locale' | 'appearance'>;

/** Stripe's hosted card fields. Card numbers stay inside Stripe's frames, never in this app. */
export type Card = {
  /** A one-time confirmation token the server uses to charge the order amount. */
  token(): Promise<string>;
  /** Shows the bank's 3-D Secure check for a payment the server started. */
  challenge(clientSecret: string): Promise<void>;
  destroy(): void;
};

export async function mountCard(
  publishableKey: string,
  field: HTMLElement,
  amountMinor: number,
  currency: string,
  presentation?: 'checkout',
): Promise<Card> {
  const stripe = await load(publishableKey);
  // The amount only drives the form's display; the server charges the order's stored total.
  const elements = stripe.elements({
    mode: 'payment',
    amount: amountMinor,
    currency: currency.toLowerCase(),
    // StripePaymentAdapter must allow the same types, or Stripe refuses the token.
    allowedPaymentMethodTypes: ['card'],
    ...(presentation === 'checkout' ? checkoutPresentation : undefined),
  });
  const element = elements.create('payment');
  element.mount(field);
  return {
    async token() {
      const { error: invalid } = await elements.submit();
      if (invalid)
        throw new Error(invalid.message ?? 'Check your card details.');
      const { error, confirmationToken } = await stripe.createConfirmationToken(
        { elements },
      );
      if (error) throw new Error(error.message ?? 'Check your card details.');
      return confirmationToken.id;
    },
    challenge: (clientSecret) => nextAction(stripe, clientSecret),
    destroy: () => element.destroy(),
  };
}

/** Resumes the bank check for a payment started earlier, without the card fields. */
export async function bankCheck(publishableKey: string, clientSecret: string) {
  await nextAction(await load(publishableKey), clientSecret);
}

async function load(publishableKey: string) {
  const stripe = await loadStripe(publishableKey);
  if (!stripe) throw new Error('Stripe.js is unavailable.');
  return stripe;
}

async function nextAction(stripe: Stripe, clientSecret: string) {
  const { error } = await stripe.handleNextAction({ clientSecret });
  if (error)
    throw new Error(error.message ?? 'The bank check was not completed.');
}
