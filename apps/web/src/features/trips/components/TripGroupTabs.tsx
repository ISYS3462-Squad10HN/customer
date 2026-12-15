import { bookingGroups } from '../model/booking.types';
import type { BookingGroup } from '../model/booking.types';
import { groupLabels } from '../model/bookingStatus';

export function TripGroupTabs({
  group,
  onChange,
}: {
  group: BookingGroup;
  onChange: (group: BookingGroup) => void;
}) {
  return (
    <nav aria-label="Booking groups" className="trips-groups">
      {bookingGroups.map((value) => (
        <button
          key={value}
          type="button"
          className="rs-button"
          aria-pressed={value === group}
          onClick={() => onChange(value)}
        >
          {groupLabels[value]}
        </button>
      ))}
    </nav>
  );
}
