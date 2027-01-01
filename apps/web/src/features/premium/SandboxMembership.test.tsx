import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { SandboxMembership } from './SandboxMembership';

const mocks = vi.hoisted(() => ({ config: vi.fn() }));
vi.mock('../commerce/CardForm', () => ({ usePaymentConfig: mocks.config }));
vi.mock('../commerce/PremiumPage', () => ({
  PremiumPage: ({ sandboxOnly }: { sandboxOnly: boolean }) => (
    <div>{sandboxOnly ? 'sandbox card checkout' : 'demo checkout'}</div>
  ),
}));

test('shows only the fallback until the server confirms a test card configuration', () => {
  const props = {
    href: '/account/premium',
    navigate: vi.fn(),
    fallback: <p>Membership</p>,
  };
  for (const key of [undefined, null]) {
    mocks.config.mockReturnValue({ key, failed: true });
    expect(renderToStaticMarkup(<SandboxMembership {...props} />)).toContain(
      'Membership',
    );
  }
  mocks.config.mockReturnValue({ key: 'pk_test_fixture', failed: false });
  const html = renderToStaticMarkup(<SandboxMembership {...props} />);
  expect(html).toContain('sandbox card checkout');
  expect(html).not.toContain('demo checkout');
  expect(mocks.config).toHaveBeenCalledWith(false);
});
