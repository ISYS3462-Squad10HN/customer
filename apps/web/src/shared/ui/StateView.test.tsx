// @vitest-environment jsdom
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test } from 'vitest';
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
