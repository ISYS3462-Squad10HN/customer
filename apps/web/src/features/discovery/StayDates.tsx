import { followPortalLink, navigate } from '../../app/navigation';
import { DateRange } from './DateRange';
import { marketFor } from './destinations';
import { searchHref } from './searchCriteria';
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

export function UpdateRoomStay({
  providerId,
  roomId,
  branchId,
  criteria,
  problem,
}: {
  providerId: string;
  roomId?: string;
  branchId?: string;
  criteria: StayCriteria;
  problem?: { message: string; control: string };
}) {
  const market = marketFor(criteria.cityCode);
  const editGuests =
    problem?.control === '.party-trigger' && market
      ? searchHref({
          ...criteria,
          city: market.city,
          country: market.country,
          roomTypes: criteria.roomTypes ?? [],
          amenities: criteria.amenities ?? [],
          categories: criteria.categories ?? [],
        })
      : undefined;
  return (
    <section className="room-page rs-stay">
      <h1>Update your stay</h1>
      <p role="alert" className="rs-status rs-status--error">
        {problem?.message ??
          'Your check-in date has passed. Choose new dates to see current availability.'}
      </p>
      {editGuests ? (
        <a
          href={editGuests}
          onClick={(event) => followPortalLink(event, editGuests)}
        >
          Edit guests and rooms
        </a>
      ) : (
        <StayDates
          providerId={providerId}
          roomId={roomId}
          branchId={branchId}
          stay={criteria}
          name={roomId ? 'this room' : 'this provider'}
        />
      )}
    </section>
  );
}
