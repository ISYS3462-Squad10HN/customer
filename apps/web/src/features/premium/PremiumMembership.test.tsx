// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { PremiumMembership } from './PremiumMembership';
import type { ComponentProps } from 'react';
import type { Membership } from './membership';

const now = Date.parse('2026-12-09T10:00:00Z');
const standard = {
  tier: 'STANDARD',
  status: 'ACTIVE',
  startedAt: null,
  validUntil: null,
} satisfies Membership;
const premium = {
  tier: 'PREMIUM',
  status: 'ACTIVE',
  startedAt: '2026-11-20T09:00:00Z',
  validUntil: '2027-11-20T09:00:00Z',
} satisfies Membership;

function renderMembership(
  props: Partial<ComponentProps<typeof PremiumMembership>> = {},
) {
  return renderToStaticMarkup(
    <PremiumMembership
      account={{ status: 'ready', membership: standard }}
      checkout="idle"
      now={now}
      onStartCheckout={vi.fn()}
      onRefreshMembership={vi.fn()}
      {...props}
    />,
  );
}

test('checkout, recovery and refresh keep focus on membership when the button changes', () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const container = document.body.appendChild(document.createElement('div'));
  const root = createRoot(container);
  const start = vi.fn();
  const recover = vi.fn();
  const refresh = vi.fn();
  function render(checkout: 'idle' | 'unavailable' | 'pending') {
    act(() => {
      root.render(
        <PremiumMembership
          account={{ status: 'ready', membership: standard }}
          checkout={checkout}
          now={now}
          onStartCheckout={start}
          onRecoverCheckout={recover}
          onRefreshMembership={refresh}
        />,
      );
    });
  }
  function activate(label: string) {
    const button = Array.from(container.querySelectorAll('button')).find(
      (candidate) => candidate.textContent === label,
    )!;
    button.focus();
    act(() => button.click());
  }
  try {
    render('idle');
    const status = container.querySelector('[aria-live="polite"]');
    activate('Buy Premium');
    render('unavailable');
    expect(start).toHaveBeenCalledOnce();
    expect(document.activeElement).toBe(status);
    activate('Recover original checkout');
    render('pending');
    expect(recover).toHaveBeenCalledOnce();
    expect(document.activeElement).toBe(status);
    activate('Check membership status');
    expect(refresh).toHaveBeenCalledOnce();
    expect(document.activeElement).toBe(status);
  } finally {
    act(() => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  }
});

test('offers same-attempt recovery only for an unverified Standard checkout', () => {
  const onRecoverCheckout = vi.fn();
  expect(
    renderMembership({ checkout: 'unavailable', onRecoverCheckout }),
  ).toContain('Recover original checkout');
  expect(
    renderMembership({ checkout: 'pending', onRecoverCheckout }),
  ).not.toContain('Recover original checkout');
});

test('offers the annual price to a Standard account with events locked', () => {
  const markup = renderMembership();

  expect(markup).toContain('USD 100 for one year');
  expect(markup).toContain('class="rs-button rs-button--primary"');
  expect(markup).toContain('Regional events require active Premium.');
  expect(markup).toContain('type="button">Buy Premium</button>');
});

test.each([
  ['starting', 'Opening secure checkout'],
  ['pending', 'Waiting for payment confirmation'],
  ['unavailable', 'We couldn’t verify checkout'],
  ['storage-error', 'Checkout is paused.'],
] as const)(
  'prevents a second checkout while the outcome is %s',
  (checkout, message) => {
    const markup = renderMembership({ checkout });

    expect(markup).toContain(message);
    expect(markup).toContain('type="button" disabled="">Buy Premium</button>');
    expect(markup).not.toContain('Regional events are available.');
  },
);

test.each([
  ['declined', 'The payment was declined.'],
  ['cancelled', 'Checkout was cancelled.'],
] as const)(
  'permits retry after an explicitly %s attempt',
  (checkout, message) => {
    const markup = renderMembership({ checkout });

    expect(markup).toContain(message);
    expect(markup).toContain('type="button">Buy Premium</button>');
    expect(markup).toContain('Standard membership');
  },
);

test.each(['loading', 'unavailable'] as const)(
  'keeps checkout disabled when membership is %s',
  (status) => {
    const markup = renderMembership({ account: { status } });

    expect(markup).toContain(
      status === 'loading'
        ? 'Checking membership'
        : 'We couldn’t load your membership',
    );
    expect(markup).toContain('type="button" disabled="">Buy Premium</button>');
    if (status === 'loading') expect(markup).toContain('rs-skeleton');
  },
);

test('shows an active Premium period after a confirmed membership read', () => {
  const markup = renderMembership({
    account: { status: 'ready', membership: premium },
    checkout: 'pending',
  });

  expect(markup).toContain('rs-state--success');
  expect(markup).toContain('rs-pulse');
  expect(markup).toContain('Premium valid until');
  expect(markup).toContain('UTC');
  expect(markup).toContain('Regional events are available.');
  expect(markup).not.toContain('Buy Premium');
  expect(markup).not.toContain('Waiting for payment confirmation');
});

test('locks regional events at the exact validity boundary', () => {
  const markup = renderMembership({
    account: { status: 'ready', membership: premium },
    now: Date.parse(premium.validUntil),
  });

  expect(markup).toContain('Standard membership');
  expect(markup).toContain('Premium ended');
  expect(markup).toContain('Regional events require active Premium.');
  expect(markup).toContain('type="button">Buy Premium</button>');
});

test('announces an unavailable membership as an alert that explains the disabled purchase', () => {
  const markup = renderMembership({ account: { status: 'unavailable' } });

  expect(markup).toMatch(/role="alert"[^>]*>We couldn’t load your membership/);
  expect(markup).toContain('Check membership status');
  expect(markup).not.toMatch(/disabled=""[^>]*>Check membership status/);
});

test.each([
  'declined',
  'expired-card',
  'insufficient-funds',
  'unavailable',
  'storage-error',
] as const)('announces the %s checkout failure as an alert', (checkout) => {
  const markup = renderMembership({ checkout });

  expect(markup).toMatch(/role="alert"/);
});

test('does not alert for an idle or pending checkout', () => {
  expect(renderMembership({ checkout: 'idle' })).not.toContain('role="alert"');
  expect(renderMembership({ checkout: 'pending' })).not.toContain(
    'role="alert"',
  );
});

test('explains why purchase and status checks are disabled while offline', () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.spyOn(window.navigator, 'onLine', 'get').mockReturnValue(false);
  const container = document.body.appendChild(document.createElement('div'));
  const root = createRoot(container);
  try {
    act(() => {
      root.render(
        <PremiumMembership
          account={{ status: 'ready', membership: standard }}
          checkout="unavailable"
          now={now}
          onStartCheckout={vi.fn()}
          onRecoverCheckout={vi.fn()}
          onRefreshMembership={vi.fn()}
        />,
      );
    });
    const buttons = Array.from(container.querySelectorAll('button'));
    expect(buttons.length).toBeGreaterThan(0);
    expect(buttons.every((button) => button.disabled)).toBe(true);
    expect(container.textContent).toContain('You’re offline');
  } finally {
    act(() => root.unmount());
    container.remove();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  }
});
