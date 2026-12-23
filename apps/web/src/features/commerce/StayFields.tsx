import { useState } from 'react';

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

/** A date in Hanoi, counted from today there. */
function day(offset: number) {
  return new Date(Date.now() + offset * DAY_MS + HANOI_OFFSET_MS)
    .toISOString()
    .slice(0, 10);
}

/** Reads StayFields from a submitted form, or explains why the stay is impossible. */
export function readStay(
  data: FormData,
  maxNights = Infinity,
): PartnerStayRequest {
  const stay = {
    ...hanoiRoom,
    checkInDate: String(data.get('checkIn')),
    checkOutDate: String(data.get('checkOut')),
    adults: Number(data.get('adults')),
    children: Number(data.get('children')),
    roomQuantity: Number(data.get('rooms')),
  };
  const nights =
    (Date.parse(stay.checkOutDate) - Date.parse(stay.checkInDate)) / DAY_MS;
  if (!Number.isFinite(nights))
    throw new Error('Choose your check-in and check-out dates.');
  if (stay.checkInDate < day(0))
    throw new Error('Choose a check-in date from today.');
  if (nights <= 0) throw new Error('Choose a check-out date after check-in.');
  if (nights > maxNights) throw new Error(`Book at most ${maxNights} nights.`);
  if (![stay.adults, stay.children, stay.roomQuantity].every(Number.isInteger))
    throw new Error('Use whole numbers for guests and rooms.');
  if (stay.adults < 1) throw new Error('Choose at least one adult.');
  const guests = stay.adults + stay.children;
  if (
    stay.children < 0 ||
    guests < stay.roomQuantity ||
    guests > 2 * stay.roomQuantity
  )
    throw new Error('Choose one or two guests per room.');
  return stay;
}

export function StayFields({ initial }: { initial?: PartnerStayRequest }) {
  const [checkIn, setCheckIn] = useState(initial?.checkInDate ?? day(7));
  const party = {
    adults: { min: 1, max: 8, value: initial?.adults ?? 2 },
    children: { min: 0, max: 8, value: initial?.children ?? 0 },
    rooms: { min: 1, max: 4, value: initial?.roomQuantity ?? 1 },
  };
  return (
    <>
      <label>
        Check-in
        <input
          className="rs-field"
          type="date"
          name="checkIn"
          required
          min={day(0)}
          value={checkIn}
          onChange={(event) => setCheckIn(event.target.value)}
        />
      </label>
      <label>
        Check-out
        <input
          className="rs-field"
          type="date"
          name="checkOut"
          required
          min={checkIn}
          defaultValue={initial?.checkOutDate ?? day(8)}
        />
      </label>
      <div className="partner-party">
        {(['adults', 'children', 'rooms'] as const).map((name) => (
          <label key={name}>
            {partyLabels[name]}
            <input
              className="rs-field"
              type="number"
              name={name}
              min={party[name].min}
              max={party[name].max}
              required
              defaultValue={party[name].value}
            />
          </label>
        ))}
      </div>
    </>
  );
}
