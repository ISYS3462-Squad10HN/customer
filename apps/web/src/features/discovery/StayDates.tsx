import { useState } from 'react';
import type { FormEvent } from 'react';
import { navigate } from '../../app/navigation';
import { useDialog } from '../../shared/headless/useDialog';
import { marketTimeZone } from './destinations';
import { providerRoomsHref, roomDetailHref } from './roomList';
import type { StayCriteria } from './searchCriteria';
import './rooms.css';

// Use calendar arithmetic so the suggested night works at market midnight and year boundaries.
export function suggestedNight(now: Date, cityCode?: string) {
  const timeZone = marketTimeZone(cityCode);
  const localDay = new Intl.DateTimeFormat(
    'sv-SE',
    timeZone ? { timeZone } : undefined,
  ).format(now);
  const day = new Date(localDay + 'T00:00:00Z');
  function nextDay() {
    day.setUTCDate(day.getUTCDate() + 1);
    return day.toISOString().slice(0, 10);
  }
  return { today: localDay, arrival: nextDay(), departure: nextDay() };
}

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
  const { dialogProps, titleId, openDialog, closeDialog } = useDialog();
  const [night, setNight] = useState<ReturnType<typeof suggestedNight>>();
  const [arrival, setArrival] = useState('');
  const [departure, setDeparture] = useState('');
  const label = stay.checkInDate ? 'Change dates' : 'Choose dates';
  function show(trigger: HTMLButtonElement) {
    const next = suggestedNight(new Date(), stay.cityCode);
    setNight(next);
    setArrival(stay.checkInDate ?? next.arrival);
    setDeparture(stay.checkOutDate ?? next.departure);
    openDialog(trigger);
  }
  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const updated = {
      ...stay,
      checkInDate: arrival,
      checkOutDate: departure,
      adults: stay.adults ?? 2,
      children: stay.children ?? 0,
      roomQuantity: stay.roomQuantity ?? 1,
    };
    const href = roomId
      ? roomDetailHref(providerId, roomId, branchId, updated)
      : providerRoomsHref(providerId, updated);
    if (href) {
      closeDialog();
      navigate(href);
    }
  }
  return (
    <>
      <button
        type="button"
        className="rs-button rs-button--primary"
        aria-haspopup="dialog"
        aria-label={label + ' for ' + name}
        onClick={(event) => show(event.currentTarget)}
      >
        {label}
      </button>
      <dialog className="stay-dates" {...dialogProps}>
        <form onSubmit={apply}>
          <h2 id={titleId}>
            {label} for {name}
          </h2>
          <label>
            Check-in
            <input
              className="rs-field"
              type="date"
              required
              min={night?.today}
              value={arrival}
              onChange={(event) => setArrival(event.target.value)}
            />
          </label>
          <label>
            Check-out
            <input
              className="rs-field"
              type="date"
              required
              min={arrival || night?.today}
              value={departure}
              onChange={(event) => setDeparture(event.target.value)}
            />
          </label>
          {arrival && departure && departure <= arrival && (
            <p className="rs-status rs-status--error" role="alert">
              Check-out must be after check-in.
            </p>
          )}
          <div className="stay-dates__actions">
            <button className="rs-button" type="button" onClick={closeDialog}>
              Cancel
            </button>
            <button
              className="rs-button rs-button--primary"
              disabled={!!arrival && !!departure && departure <= arrival}
            >
              Check availability
            </button>
          </div>
        </form>
      </dialog>
    </>
  );
}
