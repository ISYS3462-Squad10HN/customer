import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { EventAdminList } from './EventAdminList';
import type { AdminListState } from './EventAdminList';

const row = {
  isLocked: false,
  eventId: 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003',
  name: 'Spring Festival',
  city: 'Seoul',
  country: 'KR',
  startDate: '2027-04-12',
  endDate: '2027-04-18',
} as const;

function render(state: AdminListState) {
  return renderToStaticMarkup(<EventAdminList state={state} retry={vi.fn()} />);
}

test('uses the event id for edit links even when names match', () => {
  const twin = {
    ...row,
    eventId: 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0004',
    endDate: row.startDate,
  };
  const html = render({ status: 'ready', items: [row, twin] });
  for (const event of [row, twin]) {
    expect(html).toContain('href="/admin/events/' + event.eventId + '/edit"');
  }
  expect(html).toContain('aria-label="Edit Spring Festival"');
  expect(html).toContain('Seoul, KR');
  expect(html.match(/<time /g)).toHaveLength(3);
});

test('only an empty, successful admin read offers creation without existing rows', () => {
  const html = render({ status: 'ready', items: [] });
  expect(html).toContain('No regional events yet');
  expect(html).toContain('href="/admin/events/new"');
  expect(html).not.toContain('/edit');
});

test.each([
  [{ status: 'loading' }, 'Loading events'],
  [{ status: 'unavailable' }, 'Retry'],
  [{ status: 'forbidden' }, 'administrator account'],
  [
    { status: 'ready', items: [row, { isLocked: true, eventId: 'locked' }] },
    'administrator account',
  ],
] satisfies [AdminListState, string][])(
  'hides all admin actions when the list is not usable (%s)',
  (state, message) => {
    const html = render(state);
    expect(html).toContain(message);
    expect(html).not.toContain('href=');
    expect(html).not.toContain(row.name);
    expect(html).not.toContain(row.eventId);
  },
);
