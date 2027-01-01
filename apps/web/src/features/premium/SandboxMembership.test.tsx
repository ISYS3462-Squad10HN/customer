import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { SandboxMembership } from './SandboxMembership';

const mocks = vi.hoisted(() => ({ config: vi.fn(), purchase: vi.fn() }));
vi.mock('../commerce/CardForm', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../commerce/CardForm')>()),
  usePaymentConfig: mocks.config,
}));
vi.mock('../commerce/PremiumPage', () => ({
  PremiumPage: (props: { sandboxOnly: boolean }) => {
    mocks.purchase(props);
    return (
      <div>{props.sandboxOnly ? 'sandbox card checkout' : 'demo checkout'}</div>
    );
  },
}));

test('shows only the fallback until the server confirms a test card configuration', () => {
  const props = {
    href: '/account/premium',
    navigate: vi.fn(),
    fallback: <p>Membership</p>,
  };
  const retry = vi.fn();
  mocks.config.mockReturnValue({ key: undefined, failed: true, retry });
  const failed = renderToStaticMarkup(<SandboxMembership {...props} />);
  expect(failed).toContain('Membership');
  expect(failed).toContain('Retry payment options');
  expect(failed).not.toContain('sandbox card checkout');

  mocks.config.mockReturnValue({ key: null, failed: false, retry });
  const disabled = renderToStaticMarkup(<SandboxMembership {...props} />);
  expect(disabled).toContain('Membership');
  expect(disabled).not.toContain('Retry payment options');
  expect(disabled).not.toContain('sandbox card checkout');

  const config = { key: 'pk_test_fixture', failed: false, retry };
  mocks.config.mockReturnValue(config);
  const html = renderToStaticMarkup(<SandboxMembership {...props} />);
  expect(html).toContain('sandbox card checkout');
  expect(html).not.toContain('demo checkout');
  expect(mocks.config).toHaveBeenCalledWith(false, true);
  expect(mocks.purchase).toHaveBeenLastCalledWith(
    expect.objectContaining({ paymentConfig: config }),
  );
});

test('a known payment remains on the recovery view when payment configuration is off', () => {
  const config = { key: null, failed: false, retry: vi.fn() };
  mocks.config.mockReturnValue(config);
  const html = renderToStaticMarkup(
    <SandboxMembership
      href="/account/premium?paymentId=019af234-5100-7000-8d00-000000000002"
      navigate={vi.fn()}
      fallback={<p>Membership</p>}
    />,
  );
  expect(html).toContain('sandbox card checkout');
  expect(mocks.purchase).toHaveBeenLastCalledWith(
    expect.objectContaining({ paymentConfig: config }),
  );
});
