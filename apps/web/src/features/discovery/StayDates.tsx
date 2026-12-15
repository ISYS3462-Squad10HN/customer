import { navigate } from '../../app/navigation';
import { DateRange } from './DateRange';
export { suggestedNight } from './DateRange';
import { providerRoomsHref, roomDetailHref } from './roomList';
import type { StayCriteria } from './searchCriteria';
import './rooms.css';

export function StayDates({
  stay,
  providerId,
  roomId,
  name,
}: {
  stay: StayCriteria;
  providerId: string;
  roomId?: string;
  name: string;
}) {
  return (
    <DateRange
      stay={stay}
      name={name}
      action="Check availability"
      onApply={({ arrival, departure }) => {
        const updated = {
          ...stay,
          checkInDate: arrival,
          checkOutDate: departure,
          adults: stay.adults ?? 2,
          children: stay.children ?? 0,
          roomQuantity: stay.roomQuantity ?? 1,
        };
        const href = roomId
          ? roomDetailHref(providerId, roomId, updated)
          : providerRoomsHref(providerId, updated);
        if (href) navigate(href);
      }}
    />
  );
}
