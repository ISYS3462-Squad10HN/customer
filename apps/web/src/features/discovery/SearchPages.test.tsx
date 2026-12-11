import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { ProviderSearchFeedback } from './ProviderResults';
import { DiscoveryHome, DiscoverySearch } from './SearchPages';

const stay =
  'city=Tokyo&country=JP&cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15&adults=3&children=0&roomQuantity=2';

test('Home renders the submitted values from its history entry', () => {
  const markup = renderToStaticMarkup(
    <DiscoveryHome href={`/?${stay}`} navigate={vi.fn()} />,
  );
  expect(markup).toContain('<h1>Find a stay</h1>');
  expect(markup).toContain('value="JP-TYO" selected="">Tokyo');
  expect(markup).toContain('name="checkInDate" value="2027-01-12"');
  expect(markup).toContain('name="roomQuantity" value="2"');
});

test('Search restores valid details and offers recovery for a mismatched market', () => {
  const render = (href: string) =>
    renderToStaticMarkup(<DiscoverySearch href={href} navigate={vi.fn()} />);
  expect(render(`/search?${stay}`)).toContain('Searching for rooms');
  expect(render(`/search?${stay.replace('Tokyo', 'Kyoto')}`)).toContain(
    'This search link has invalid criteria.',
  );
  expect(render('/search')).not.toContain('role="alert"');
});

test('the result view keeps invalid, empty and unavailable outcomes distinct', () => {
  const retry = vi.fn();
  expect(
    renderToStaticMarkup(
      <ProviderSearchFeedback state={{ kind: 'invalid' }} retry={retry} />,
    ),
  ).toContain('Check your search criteria');
  expect(
    renderToStaticMarkup(
      <ProviderSearchFeedback
        state={{ kind: 'results', providers: [] }}
        retry={retry}
      />,
    ),
  ).toContain('No rooms found.');
  const outage = renderToStaticMarkup(
    <ProviderSearchFeedback state={{ kind: 'unavailable' }} retry={retry} />,
  );
  expect(outage).toContain('Could not load rooms right now.');
  expect(outage).toContain('Retry search');
  const provider = {
    providerId: 'fixture-provider-id',
    providerName: 'Tokyo B Hotel',
    category: 'HOTEL' as const,
    totalAvailableRooms: 4,
    startingPricePerNight: 58,
  };
  const match = renderToStaticMarkup(
    <ProviderSearchFeedback
      state={{ kind: 'results', providers: [provider] }}
      retry={retry}
    />,
  );
  expect(match).toContain('Tokyo B Hotel');
  expect(match).toContain('4 rooms available');
  expect(match).toContain('58.00');
});
