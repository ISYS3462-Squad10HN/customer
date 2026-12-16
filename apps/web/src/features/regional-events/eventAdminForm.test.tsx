import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test, vi } from 'vitest';
import { EventAdminForm } from './EventAdminForm';
import { changedEventFields, readEventForm } from './eventWrite';
import { useEventAdminActions } from './useEventAdminActions';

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
  [{ startDate: '2027-4-12' }, 'Enter a valid start date'],
  [{ endDate: '2027-02-30' }, 'Enter a valid end date'],
  [{ endDate: '2027-99-01' }, 'Enter a valid end date'],
  [
    { endDate: '2027-04-11' },
    'The end date must be on or after the start date',
  ],
] as const)('rejects an invalid edit (%o)', (fields, message) => {
  expect(readEventForm(data(fields), markets)).toEqual({
    field: Object.keys(fields)[0],
    error: expect.stringContaining(message),
  });
});

test.each(['name', 'description', 'cityCode', 'startDate', 'endDate'] as const)(
  'associates the error only with the invalid %s control',
  (field) => {
    const markup = renderToStaticMarkup(
      <EventAdminForm
        markets={markets}
        onSubmit={vi.fn()}
        error={{ field, error: 'Check this value.' }}
      />,
    );
    const control = markup
      .split('<')
      .find((tag) => tag.includes(`name="${field}"`));
    expect(control).toContain('aria-invalid="true"');
    expect(markup.match(/aria-invalid="true"/g)).toHaveLength(1);
    const help = control?.match(/aria-describedby="([^"]+)"/)?.[1];
    expect(markup).toContain(`id="${help}" role="alert">Check this value.`);
  },
);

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

test('offers named removal confirmation only for an existing event', () => {
  const props = { markets, onSubmit: vi.fn(), onRemove: vi.fn() };
  expect(renderToStaticMarkup(<EventAdminForm {...props} />)).not.toContain(
    '<dialog',
  );

  const markup = renderToStaticMarkup(
    <EventAdminForm {...props} event={event} />,
  );
  expect(markup).toContain('Remove Spring Festival?');
  expect(markup).toContain('aria-labelledby=');
  expect(markup).toContain('Keep event');
  expect(markup).toContain('Confirm removal');
});

test('requires an explicit reload instead of resubmitting a stale event', () => {
  const markup = renderToStaticMarkup(
    <EventAdminForm
      event={event}
      markets={markets}
      onSubmit={vi.fn()}
      conflict={{ reloadLatest: vi.fn() }}
    />,
  );
  expect(markup).toContain('Reload latest event');
  expect(markup).toContain('type="submit" disabled="">Save event');
  expect(markup).toContain('value="Spring Festival"');
});

test('prevents stale submission and invokes removal only from an open confirmation', () => {
  const submit = vi.fn();
  const remove = vi.fn();
  const collect =
    vi.fn<(actions: ReturnType<typeof useEventAdminActions>) => void>();
  function Probe({ blocked }: { blocked: boolean }) {
    collect(
      useEventAdminActions({ blocked, onSubmit: submit, onRemove: remove }),
    );
    return null;
  }
  renderToStaticMarkup(<Probe blocked />);
  renderToStaticMarkup(<Probe blocked={false} />);
  const blocked = collect.mock.calls[0]?.[0];
  const ready = collect.mock.calls[1]?.[0];
  if (!blocked || !ready) throw new Error('Admin actions did not render');
  const submission = { preventDefault: vi.fn() } as unknown as Parameters<
    typeof blocked.submit
  >[0];
  blocked.submit(submission);
  expect(submission.preventDefault).toHaveBeenCalledOnce();
  expect(submit).not.toHaveBeenCalled();
  ready.submit(submission);
  expect(submit).toHaveBeenCalledWith(submission);

  const focus = vi.fn();
  const click = { currentTarget: { focus } } as unknown as Parameters<
    typeof ready.askToRemove
  >[0];
  const modal = {
    open: false,
    showModal() {
      this.open = true;
    },
    close() {
      this.open = false;
    },
  };
  ready.dialogProps.ref.current = modal as HTMLDialogElement;
  blocked.dialogProps.ref.current = modal as HTMLDialogElement;
  blocked.askToRemove(click);
  ready.confirmRemoval();
  expect(focus).not.toHaveBeenCalled();
  expect(remove).not.toHaveBeenCalled();

  ready.askToRemove(click);
  expect(focus).toHaveBeenCalledOnce();
  blocked.confirmRemoval();
  expect(remove).not.toHaveBeenCalled();
  ready.confirmRemoval();
  ready.confirmRemoval();
  expect(remove).toHaveBeenCalledOnce();
  expect(modal.open).toBe(false);
});
