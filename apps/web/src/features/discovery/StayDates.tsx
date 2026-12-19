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
  branchId,
  name,
}: {
  stay: StayCriteria;
  providerId: string;
  roomId?: string;
  branchId?: string;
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
          ? roomDetailHref(providerId, roomId, updated, branchId)
          : providerRoomsHref(providerId, updated);
        if (href) navigate(href);
      }}
    />
  );
}

export function ExpiredStay({
  providerId,
  roomId,
  branchId,
  criteria,
}: {
  providerId: string;
  roomId?: string;
  branchId?: string;
  criteria: StayCriteria;
}) {
  return (
    <section className="room-page rs-stay">
      <h1>Update your stay</h1>
      <p role="alert" className="rs-status rs-status--error">
        Your check-in date has passed. Choose new dates to see current
        availability.
      </p>
      <StayDates
        providerId={providerId}
        roomId={roomId}
        branchId={branchId}
        stay={criteria}
        name={roomId ? 'this room' : 'this provider'}
      />
    </section>
  );
}
