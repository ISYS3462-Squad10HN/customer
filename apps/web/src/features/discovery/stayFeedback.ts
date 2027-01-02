import type { StayCriteria } from './searchCriteria';
import type { FailureInfo } from './discoveryRequest';

export const roomsExceedGuests =
  'Choose at least one guest per room or reduce the number of rooms.';
export const stayTooLong = 'Choose a stay of 30 nights or fewer.';

export function invalidStayMessage(issue: FailureInfo['stayIssue']) {
  if (issue === 'roomQuantity') return roomsExceedGuests;
  if (issue === 'checkOutDate') return stayTooLong;
  return undefined;
}

export function localStayNightLimit(cityCode?: string) {
  return /^(JP|KR)-/.test(cityCode ?? '') ? 30 : undefined;
}

export function stayProblem(stay: StayCriteria) {
  // Legacy links may omit the party; the search form submits its defaults.
  if (
    stay.adults !== undefined &&
    stay.roomQuantity !== undefined &&
    stay.roomQuantity > stay.adults + (stay.children ?? 0)
  )
    return { message: roomsExceedGuests, control: '.party-trigger' };
  const max = localStayNightLimit(stay.cityCode);
  if (
    max !== undefined &&
    stay.checkInDate &&
    stay.checkOutDate &&
    Date.parse(stay.checkOutDate) - Date.parse(stay.checkInDate) >
      max * 86400000
  )
    return { message: stayTooLong, control: '.date-launch' };
  return undefined;
}
