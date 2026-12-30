import { useId, useState, type ChangeEvent, type ReactNode } from 'react';
import { FieldShell, describedBy } from '../registration/FieldShell';

export const hanoiRoom = {
  providerId: '10b585c2-146d-4be1-aefb-bffe77ba0749',
  roomId: '8cc667ad-ddec-470a-98b5-a21a8eac2994',
  cityCode: 'VN-HAN',
};
export type PartnerStayRequest = typeof hanoiRoom & {
  checkInDate: string;
  checkOutDate: string;
  adults: number;
  children: number;
  roomQuantity: number;
};

const DAY_MS = 86_400_000;
const HANOI_OFFSET_MS = 7 * 3_600_000;
const partyLabels = { adults: 'Adults', children: 'Children', rooms: 'Rooms' };
const stayFields = [
  'checkIn',
  'checkOut',
  'adults',
  'children',
  'rooms',
] as const;
type StayField = (typeof stayFields)[number];
type StayErrors = Partial<Record<StayField, string>>;
const limits = {
  adults: { min: 1, max: 8 },
  children: { min: 0, max: 8 },
  rooms: { min: 1, max: 4 },
};

/** A date in Hanoi, counted from today there. */
function day(offset: number) {
  return new Date(Date.now() + offset * DAY_MS + HANOI_OFFSET_MS)
    .toISOString()
    .slice(0, 10);
}

function stayErrors(data: FormData, maxNights: number): StayErrors {
  const errors: StayErrors = {};
  const checkIn = String(data.get('checkIn') ?? '');
  const checkOut = String(data.get('checkOut') ?? '');
  if (
    !/^\d{4}-\d{2}-\d{2}$/.test(checkIn) ||
    !Number.isFinite(Date.parse(checkIn))
  )
    errors.checkIn = 'Choose a check-in date.';
  else if (checkIn < day(0))
    errors.checkIn = 'Choose a check-in date from today.';
  if (
    !/^\d{4}-\d{2}-\d{2}$/.test(checkOut) ||
    !Number.isFinite(Date.parse(checkOut))
  )
    errors.checkOut = 'Choose a check-out date.';
  else if (!errors.checkIn) {
    const nights = (Date.parse(checkOut) - Date.parse(checkIn)) / DAY_MS;
    if (nights <= 0)
      errors.checkOut = 'Choose a check-out date after check-in.';
    else if (nights > maxNights)
      errors.checkOut = `Book at most ${maxNights} nights.`;
  }
  for (const name of ['adults', 'children', 'rooms'] as const) {
    const raw = String(data.get(name) ?? '').trim();
    const value = Number(raw);
    const { min, max } = limits[name];
    if (!raw || !Number.isInteger(value) || value < min || value > max)
      errors[name] =
        `Enter a whole number from ${min} to ${max} for ${partyLabels[name].toLowerCase()}.`;
  }
  if (!errors.adults && !errors.children && !errors.rooms) {
    const guests = Number(data.get('adults')) + Number(data.get('children'));
    const rooms = Number(data.get('rooms'));
    if (guests < rooms || guests > 2 * rooms)
      errors.rooms = 'Choose one or two guests per room.';
  }
  return errors;
}

/** Keep field errors attached to their controls and focus the first one on submit. */
export function useStayValidation(maxNights = Infinity) {
  const [errors, setErrors] = useState<StayErrors>({});
  function validate(form: HTMLFormElement, data: FormData) {
    const found = stayErrors(data, maxNights);
    setErrors(found);
    const first = stayFields.find((name) => found[name]);
    if (first) (form.elements.namedItem(first) as HTMLElement).focus();
    return !first;
  }
  function recheck(event: ChangeEvent<HTMLFormElement>) {
    if (!Object.values(errors).some(Boolean)) return;
    if (
      !(event.target instanceof HTMLInputElement) ||
      !stayFields.some((name) => name === event.target.name)
    )
      return;
    setErrors(stayErrors(new FormData(event.currentTarget), maxNights));
  }
  return { errors, validate, recheck };
}

/** Reads validated StayFields from a submitted form. */
export function readStay(data: FormData): PartnerStayRequest {
  const stay = {
    ...hanoiRoom,
    checkInDate: String(data.get('checkIn')),
    checkOutDate: String(data.get('checkOut')),
    adults: Number(data.get('adults')),
    children: Number(data.get('children')),
    roomQuantity: Number(data.get('rooms')),
  };
  return stay;
}

export function StayFields({
  initial,
  errors = {},
}: {
  initial?: PartnerStayRequest;
  errors?: StayErrors;
}) {
  const id = useId();
  const [checkIn, setCheckIn] = useState(initial?.checkInDate ?? day(7));
  const party = {
    adults: { ...limits.adults, value: initial?.adults ?? 2 },
    children: { ...limits.children, value: initial?.children ?? 0 },
    rooms: { ...limits.rooms, value: initial?.roomQuantity ?? 1 },
  };
  const field = (name: StayField, label: string, input: ReactNode) => (
    <FieldShell id={id + name} label={label} error={errors[name]}>
      {input}
    </FieldShell>
  );
  const accessibility = (name: StayField) => ({
    id: id + name,
    'aria-invalid': errors[name] ? true : undefined,
    'aria-describedby': describedBy(id + name, undefined, errors[name]),
  });
  return (
    <>
      {field(
        'checkIn',
        'Check-in',
        <input
          {...accessibility('checkIn')}
          className="rs-field"
          type="date"
          name="checkIn"
          required
          min={day(0)}
          value={checkIn}
          onChange={(event) => setCheckIn(event.target.value)}
        />,
      )}
      {field(
        'checkOut',
        'Check-out',
        <input
          {...accessibility('checkOut')}
          className="rs-field"
          type="date"
          name="checkOut"
          required
          min={checkIn}
          defaultValue={initial?.checkOutDate ?? day(8)}
        />,
      )}
      <div className="partner-party">
        {(['adults', 'children', 'rooms'] as const).map((name) => (
          <div key={name}>
            {field(
              name,
              partyLabels[name],
              <input
                {...accessibility(name)}
                className="rs-field"
                type="number"
                name={name}
                min={party[name].min}
                max={party[name].max}
                required
                defaultValue={party[name].value}
              />,
            )}
          </div>
        ))}
      </div>
    </>
  );
}
