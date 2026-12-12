export type EventMarket = {
  readonly city: string;
  readonly country: string;
  readonly cityCode: string;
  readonly timeZone: string;
};

export type EventWrite = EventMarket & {
  name: string;
  description: string;
  startDate: string;
  endDate: string;
};

type ParsedEvent = { event: EventWrite } | { error: string };

function readText(fields: FormData, name: string) {
  const value = fields.get(name);
  return typeof value === 'string' ? value : '';
}

function validDate(value: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(value);
  return (
    Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === value
  );
}

export function readEventForm(
  fields: FormData,
  markets: readonly EventMarket[],
): ParsedEvent {
  const name = readText(fields, 'name').trim();
  const description = readText(fields, 'description');
  const cityCode = readText(fields, 'cityCode');
  const market = markets.find((item) => item.cityCode === cityCode);
  const startDate = readText(fields, 'startDate');
  const endDate = readText(fields, 'endDate');

  if (!name || [...name].length > 200)
    return { error: 'Enter an event name of up to 200 characters.' };
  if ([...description].length > 4000)
    return { error: 'Use at most 4,000 characters for the description.' };
  if (!market) return { error: 'Select a market from the event catalogue.' };
  if (!validDate(startDate) || !validDate(endDate))
    return { error: 'Enter valid start and end dates.' };
  if (startDate > endDate)
    return { error: 'The end date must be on or after the start date.' };

  const { city, country, timeZone } = market;
  return {
    event: {
      city,
      country,
      cityCode,
      timeZone,
      name,
      description,
      startDate,
      endDate,
    },
  };
}

const editableFields = [
  'name',
  'description',
  'city',
  'country',
  'cityCode',
  'timeZone',
  'startDate',
  'endDate',
] as const satisfies readonly (keyof EventWrite)[];

export function changedEventFields(
  previous: EventWrite,
  next: EventWrite,
): Partial<EventWrite> {
  return Object.fromEntries(
    editableFields
      .filter((field) => previous[field] !== next[field])
      .map((field) => [field, next[field]]),
  );
}
