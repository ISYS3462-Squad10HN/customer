// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import {
  EmptyState,
  ErrorState,
  LoadingState,
  OfflineState,
  SuccessState,
} from './StateView';

test('empty state explains the gap and offers one call to action', () => {
  const html = renderToStaticMarkup(
    <EmptyState title="No trips yet" action={<a href="/search">Find a stay</a>}>
      Book a stay and it appears here.
    </EmptyState>,
  );
  expect(html).toContain('No trips yet');
  expect(html).toContain('href="/search"');
  expect(html).toContain('rs-state--empty');
});

test('loading state is a labelled, busy skeleton with shimmer rows', () => {
  const html = renderToStaticMarkup(
    <LoadingState label="Loading trips" rows={3} />,
  );
  expect(html).toContain('role="status"');
  expect(html).toContain('aria-busy="true"');
  expect(html).toContain('Loading trips');
  expect(html.match(/rs-skeleton__line/g)).toHaveLength(3);
});

test('the loading label is read from outside the busy rows', () => {
  const page = new DOMParser().parseFromString(
    renderToStaticMarkup(<LoadingState label="Loading trips" />),
    'text/html',
  );
  const status = page.querySelector('[role="status"]');
  expect(status?.textContent).toBe('Loading trips');
  expect(status?.closest('[aria-busy]')).toBeNull();
  expect(status?.nextElementSibling?.getAttribute('aria-busy')).toBe('true');
  expect(status?.nextElementSibling?.getAttribute('aria-hidden')).toBe('true');
});

test('a mounted skeleton announces each reload from the same status element', async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const host = document.createElement('div');
  document.body.append(host);
  const root = createRoot(host);
  const render = (loading: boolean) =>
    act(async () =>
      root.render(
        <StrictMode>
          <LoadingState loading={loading} label="Loading bookings…" />
        </StrictMode>,
      ),
    );
  try {
    await render(true);
    const status = host.querySelector('[role="status"]');
    expect(status?.textContent).toBe('Loading bookings…');
    expect(host.querySelector('.rs-skeleton')).not.toBeNull();
    await render(false);
    expect(host.querySelector('[role="status"]')).toBe(status);
    expect(status?.textContent).toBe('');
    expect(host.querySelector('.rs-skeleton')).toBeNull();
    // A repeated message differs from the one before it, so it is read again.
    await render(true);
    expect(status?.textContent).toBe('Loading bookings…\u00A0');
    await render(false);
    await render(true);
    expect(status?.textContent).toBe('Loading bookings…');
  } finally {
    await act(async () => root.unmount());
    host.remove();
    vi.unstubAllGlobals();
  }
});

test('error state is announced and carries a single next action', () => {
  const html = renderToStaticMarkup(
    <ErrorState
      title="We couldn’t load your trips"
      action={<button type="button">Try again</button>}
    />,
  );
  expect(html).toContain('role="alert"');
  expect(html).toContain('Try again');
});

test('success and offline states are polite status messages', () => {
  const success = renderToStaticMarkup(
    <SuccessState title="Booking confirmed" />,
  );
  expect(success).toContain('role="status"');
  expect(success).toContain('rs-state--success');
  const offline = renderToStaticMarkup(<OfflineState />);
  expect(offline).toContain('role="status"');
  expect(offline).toContain('You’re offline');
});
