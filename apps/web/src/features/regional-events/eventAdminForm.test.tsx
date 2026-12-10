import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { EventAdminForm } from './EventAdminForm';
import { changedEventFields, readEventForm } from './eventWrite';

const seoul = {
  city: 'Seoul',
  country: 'KR',
  cityCode: 'KR-SEL',
  timeZone: 'Asia/Seoul',
};
const tokyo = {
  city: 'Tokyo',
  country: 'JP',
  cityCode: 'JP-TYO',
  timeZone: 'Asia/Tokyo',
};
const markets = [seoul, tokyo];
const event = {
  ...seoul,
  name: 'Spring Festival',
  description: '',
  startDate: '2027-04-12',
  endDate: '2027-04-18',
};

function data(overrides: Record<string, string> = {}) {
  const fields = new FormData();
  for (const [key, value] of Object.entries({ ...event, ...overrides }))
    fields.set(key, value);
  return fields;
}

test('builds a create payload using the selected catalogue market and same-day dates', () => {
  const fields = data({
    name: ' Spring Festival ',
    endDate: event.startDate,
    timeZone: 'forged',
  });
  expect(readEventForm(fields, markets)).toEqual({
    event: { ...event, endDate: event.startDate },
  });
});

test.each([
  [{ name: '' }, 'Enter an event name'],
  [{ name: 'X'.repeat(201) }, 'Enter an event name'],
  [{ description: 'x'.repeat(4001) }, 'Use at most 4,000 characters'],
  [{ cityCode: 'KR-UNK' }, 'Select a market'],
  [{ startDate: '2027-4-12' }, 'Enter valid start and end dates'],
  [{ endDate: '2027-02-30' }, 'Enter valid start and end dates'],
  [{ endDate: '2027-99-01' }, 'Enter valid start and end dates'],
  [
    { endDate: '2027-04-11' },
    'The end date must be on or after the start date',
  ],
] as const)('rejects an invalid edit (%o)', (fields, message) => {
  expect(readEventForm(data(fields), markets)).toEqual({
    error: expect.stringContaining(message),
  });
});

test('supports an omitted optional description and Unicode event names within the server limit', () => {
  const name = '🎆'.repeat(200);
  const fields = data({ name });
  fields.delete('description');
  expect(readEventForm(fields, markets)).toEqual({ event: { ...event, name } });
});

test('makes a description-only patch and includes the canonical fields when the market changes', () => {
  expect(
    changedEventFields(event, { ...event, description: 'Lantern parade' }),
  ).toEqual({
    description: 'Lantern parade',
  });
  expect(changedEventFields(event, { ...event, ...tokyo })).toEqual(tokyo);
  expect(changedEventFields(event, event)).toEqual({});
});

test('labels the required editor fields and only offers the supplied catalogue markets', () => {
  const markup = renderToStaticMarkup(
    <EventAdminForm markets={markets} onSubmit={vi.fn()} />,
  );
  expect(markup).toContain('Create regional event');
  expect(markup).toContain('Event name');
  expect(markup).toContain('Start date');
  expect(markup).toContain('End date');
  expect(markup).toContain('Seoul, KR · Asia/Seoul');
  expect(markup).toContain('Tokyo, JP · Asia/Tokyo');
});

test('shows the current edit and preserves error feedback while disabling a pending submission', () => {
  const markup = renderToStaticMarkup(
    <EventAdminForm
      event={event}
      markets={markets}
      error="Try again."
      saving
      onSubmit={vi.fn()}
    />,
  );
  expect(markup).toContain('Edit regional event');
  expect(markup).toContain('Spring Festival');
  expect(markup).toContain('<fieldset disabled=""');
  expect(markup).toContain('role="alert">Try again.');
});
