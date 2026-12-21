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

export type EventFormError = {
  field: 'name' | 'description' | 'cityCode' | 'startDate' | 'endDate';
  error: string;
};
type ParsedEvent = { event: EventWrite } | EventFormError;

function readText(fields: FormData, name: string) {
  const value = fields.get(name);
  return typeof value === 'string' ? value : '';
}

export function validDate(value: string) {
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
    return {
      field: 'name',
      error: 'Enter an event name of up to 200 characters.',
    };
  if ([...description].length > 4000)
    return {
      field: 'description',
      error: 'Use at most 4,000 characters for the description.',
    };
  if (!market)
    return {
      field: 'cityCode',
      error: 'Select a market from the event catalogue.',
    };
  if (!validDate(startDate))
    return { field: 'startDate', error: 'Enter a valid start date.' };
  if (!validDate(endDate))
    return { field: 'endDate', error: 'Enter a valid end date.' };
  if (startDate > endDate)
    return {
      field: 'endDate',
      error: 'The end date must be on or after the start date.',
    };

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
