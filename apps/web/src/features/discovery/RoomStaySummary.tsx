import type { SearchCriteria } from './searchCriteria';
import { countryName, destinationLabel, marketFor } from './destinations';

const dateFormat = new Intl.DateTimeFormat('en-GB', {
  dateStyle: 'medium',
  timeZone: 'UTC',
});
export const roomCurrency = new Intl.NumberFormat('en-US', {
  style: 'currency',
  currency: 'USD',
  currencyDisplay: 'code',
});
export const roomTypeLabels = {
  BUNK_BED: 'Bunk bed',
  SINGLE_TWIN_BED: 'Single/twin bed',
  DOUBLE_BED: 'Double bed',
};

export function StaySummary({
  stay,
  catalogueOnly = false,
}: {
  stay: SearchCriteria;
  catalogueOnly?: boolean;
}) {
  const market = marketFor(stay.cityCode);
  const guests = [
    stay.adults === undefined
      ? null
      : `${stay.adults} ${stay.adults === 1 ? 'adult' : 'adults'}`,
    !stay.children
      ? null
      : `${stay.children} ${stay.children === 1 ? 'child' : 'children'}`,
    stay.roomQuantity === undefined
      ? null
      : `${stay.roomQuantity} ${stay.roomQuantity === 1 ? 'room' : 'rooms'}`,
  ].filter(Boolean);

  return (
    <div className="stay-summary">
      <p className="stay-place">
        {(market ? destinationLabel(market) : stay.city) +
          ', ' +
          countryName(stay.country)}
      </p>
      {!catalogueOnly && stay.checkInDate && stay.checkOutDate && (
        <p className="stay-period">
          <time dateTime={stay.checkInDate}>
            {dateFormat.format(new Date(stay.checkInDate))}
          </time>
          {' to '}
          <time dateTime={stay.checkOutDate}>
            {dateFormat.format(new Date(stay.checkOutDate))}
          </time>
        </p>
      )}
      {!catalogueOnly && guests.length > 0 && (
        <p className="stay-party">{guests.join(' · ')}</p>
      )}
    </div>
  );
}
