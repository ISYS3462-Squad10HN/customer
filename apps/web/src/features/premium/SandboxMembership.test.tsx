import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { SandboxMembership } from './SandboxMembership';

const mocks = vi.hoisted(() => ({ config: vi.fn() }));
vi.mock('../commerce/CardForm', () => ({
  usePaymentConfig: mocks.config,
  PaymentOptionsStatus: ({ config }: { config: { failed: boolean } }) => (
    <div>
      {config.failed ? 'Retry payment options' : 'Loading payment options'}
    </div>
  ),
}));
vi.mock('../commerce/PremiumPage', () => ({
  PremiumPageWithConfig: ({ sandboxOnly }: { sandboxOnly: boolean }) => (
    <div>{sandboxOnly ? 'sandbox card checkout' : 'demo checkout'}</div>
  ),
}));

test('membership stays visible when card checkout is unavailable', () => {
  const props = {
    customerId: 'c-1',
    href: '/account/premium',
    navigate: vi.fn(),
    fallback: <p>Membership</p>,
  };
  mocks.config.mockReturnValue({
    key: undefined,
    failed: true,
    disabled: false,
  });
  let html = renderToStaticMarkup(<SandboxMembership {...props} />);
  expect(html).toContain('Membership');
  expect(html).toContain('Retry payment options');
  mocks.config.mockReturnValue({
    key: undefined,
    failed: false,
    disabled: false,
  });
  html = renderToStaticMarkup(<SandboxMembership {...props} />);
  expect(html).toContain('Membership');
  expect(html).toContain('Loading payment options');
  mocks.config.mockReturnValue({
    key: undefined,
    failed: false,
    disabled: true,
  });
  html = renderToStaticMarkup(<SandboxMembership {...props} />);
  expect(html).toContain('Membership');
  expect(html).not.toContain('Retry payment options');
  expect(html).not.toContain('Loading payment options');
  mocks.config.mockReturnValue({
    key: 'pk_test_fixture',
    failed: false,
    disabled: false,
  });
  html = renderToStaticMarkup(<SandboxMembership {...props} />);
  expect(html).toContain('sandbox card checkout');
  expect(html).not.toContain('demo checkout');
  expect(mocks.config).toHaveBeenCalledWith(false);
});

test('checks an existing payment even while card checkout is disabled', () => {
  mocks.config.mockReturnValue({
    key: undefined,
    failed: false,
    disabled: true,
  });
  const html = renderToStaticMarkup(
    <SandboxMembership
      customerId="c-1"
      href="/account/premium?paymentId=ab004e2e-8a21-7bd0-8c15-1e33cb4d1002"
      navigate={vi.fn()}
      fallback={<p>Membership</p>}
    />,
  );
  expect(html).toContain('sandbox card checkout');
});
