import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { EventSuggestionInbox } from './EventSuggestionInbox';
import type { InboxNotification } from './EventSuggestionInbox';

const event = {
  name: 'Seoul Spring Festival',
  city: 'Seoul',
  country: 'KR',
  cityCode: 'KR-SEL',
  startDate: '2027-04-12',
};

const hotel = {
  providerId: 'prv-11223344-5566-7788-99aa-bbccddeeff00',
  accommodationProviderName: 'Seoul Hospitality Group',
  name: 'Riverside Seoul Hotel',
  type: 'HOTEL',
  logoUrl: 'https://cdn.roomscanner.local/logos/prv-11223344.webp',
  pricePerNight: 52,
  overallRating: 4.9,
} as const;

const suggestion = {
  notificationId: '0194e08c-8a21-7bd0-8c15-1e33cb4d2001',
  type: 'EVENT_ROOMS_SUGGESTED',
  event,
  topProviders: [hotel],
} satisfies InboxNotification;

function render(notifications: readonly InboxNotification[]) {
  return renderToStaticMarkup(
    <EventSuggestionInbox notifications={notifications} />,
  );
}

test('shows event context, the Provider Portal result and a market-specific search link', () => {
  const markup = render([suggestion]);
  expect(markup).toContain('Seoul Spring Festival');
  expect(markup).toContain('Seoul, KR');
  expect(markup).toMatch(/datetime="2027-04-12"/i);
  expect(markup).toContain('Riverside Seoul Hotel');
  expect(markup).toContain('Seoul Hospitality Group');
  expect(markup).toContain('USD');
  expect(markup).toContain('52.00');
  expect(markup).toContain('Overall rating 4.9 out of 5');
  expect(markup).toContain(
    'src="https://cdn.roomscanner.local/logos/prv-11223344.webp"',
  );
  expect(markup).toContain(
    'href="/search?city=Seoul&amp;country=KR&amp;cityCode=KR-SEL"',
  );
  expect(markup.match(/<h4>/g)).toHaveLength(1);
});

test('preserves provider order and omits absent ratings and logos', () => {
  const second = {
    ...hotel,
    providerId: 'prv-other',
    name: 'Garden Resort',
    type: 'RESORT' as const,
    logoUrl: null,
    overallRating: null,
  };
  const markup = render([{ ...suggestion, topProviders: [hotel, second] }]);
  expect(markup.indexOf('Riverside Seoul Hotel')).toBeLessThan(
    markup.indexOf('Garden Resort'),
  );
  expect(markup.match(/<h4>/g)).toHaveLength(2);
  expect(markup.match(/Overall rating/g)).toHaveLength(1);
  expect(markup.match(/<img/g)).toHaveLength(1);
});

test('keeps the market link without assuming availability when the list is omitted', () => {
  const { notificationId, type } = suggestion;
  const markup = render([{ notificationId, type, event }]);
  expect(markup).toContain(
    'This notification did not include recommendations.',
  );
  expect(markup).not.toContain('No providers were available');
  expect(markup).not.toContain('<h4>');
  expect(markup).toContain(
    'href="/search?city=Seoul&amp;country=KR&amp;cityCode=KR-SEL"',
  );
});

test('keeps the city link when no providers were available', () => {
  const markup = render([{ ...suggestion, topProviders: [] }]);
  expect(markup).toContain(
    'No providers were available for these event dates.',
  );
  expect(markup).toContain('Search all accommodation in Seoul, KR');
  expect(markup).not.toContain('did not include recommendations');
  expect(markup).toContain('cityCode=KR-SEL');
  expect(markup).not.toContain('<h4>');
});

test('uses the latest inbox snapshot and deduplicates overlapping notification IDs', () => {
  const markup = render([
    suggestion,
    suggestion,
    { ...suggestion, type: 'BOOKING_CONFIRMED' },
  ]);
  expect(markup.match(/<article/g)).toHaveLength(1);
  expect(render([])).toContain('No event suggestions yet.');
});

test('skips unrelated notifications and event records without a valid market', () => {
  const markup = render([
    { ...suggestion, type: 'BOOKING_CANCELLED' },
    { ...suggestion, event: null },
    { ...suggestion, event: { ...event, city: undefined } },
    { ...suggestion, event: { ...event, cityCode: 'SEOUL' } },
    { ...suggestion, event: { ...event, country: 'JP' } },
  ]);
  expect(markup).toContain('No event suggestions yet.');
  expect(markup).not.toContain('href="/search?');
});

test('encodes display city text in a local search link and omits an unusable logo', () => {
  const markup = render([
    {
      ...suggestion,
      event: { ...event, city: 'A & B', startDate: undefined },
      topProviders: [{ ...hotel, logoUrl: 'https://' }],
    },
  ]);
  expect(markup).toContain(
    'href="/search?city=A+%26+B&amp;country=KR&amp;cityCode=KR-SEL"',
  );
  expect(markup).not.toContain('<img');
  expect(markup).not.toContain('<time');
});

test('valid-empty non-demo JP/KR recommendations link to the exact normal search route', async () => {
  vi.stubEnv('MODE', 'production');
  vi.stubEnv('DISCOVERY_FIXTURES', undefined);
  vi.stubEnv('VITE_TESTING_MARKETS', 'false');
  vi.stubEnv('VITE_PMS_MARKETS', '[]');
  vi.resetModules();
  try {
    const { parseLocalSearchHref } =
      await import('../discovery/searchCriteria');
    for (const [city, country, code] of [
      ['Osaka', 'JP', 'JP-OSA'],
      ['Busan', 'KR', 'KR-PUS'],
    ]) {
      const markup = render([
        {
          ...suggestion,
          event: { ...event, city: city!, country: country!, cityCode: code! },
          topProviders: [],
        },
      ]);
      expect(markup).toContain(
        'No providers were available for these event dates.',
      );
      const href = markup
        .match(/href="(\/search\?[^"]+)"/)?.[1]
        ?.replaceAll('&amp;', '&');
      expect(href).toBeTruthy();
      expect(parseLocalSearchHref(href!)).toMatchObject({
        kind: 'valid',
        criteria: { city, country, cityCode: code },
      });
    }
  } finally {
    vi.unstubAllEnvs();
    vi.resetModules();
  }
});
