import { useId } from 'react';
import type { FormEventHandler } from 'react';
import type { EventMarket, EventWrite } from './eventWrite';
import './event-admin-form.css';

type EventAdminFormProps = {
  event?: EventWrite;
  markets: readonly EventMarket[];
  onSubmit: FormEventHandler<HTMLFormElement>;
  error?: string;
  saving?: boolean;
};

export function EventAdminForm({
  event,
  markets,
  onSubmit,
  error,
  saving = false,
}: EventAdminFormProps) {
  const id = useId();
  return (
    <form className="event-admin-form" onSubmit={onSubmit}>
      <fieldset disabled={saving}>
        <legend>
          {event ? 'Edit regional event' : 'Create regional event'}
        </legend>
        <div className="event-admin-form__field">
          <label htmlFor={id + '-name'}>Event name</label>
          <input
            id={id + '-name'}
            name="name"
            defaultValue={event?.name}
            required
          />
        </div>
        <div className="event-admin-form__field">
          <label htmlFor={id + '-description'}>Description</label>
          <textarea
            id={id + '-description'}
            name="description"
            rows={4}
            defaultValue={event?.description}
          />
        </div>
        <div className="event-admin-form__field">
          <label htmlFor={id + '-market'}>Market</label>
          <select
            id={id + '-market'}
            name="cityCode"
            defaultValue={event?.cityCode ?? ''}
            required
          >
            <option value="" disabled>
              Select a market
            </option>
            {markets.map(({ cityCode, city, country, timeZone }) => (
              <option key={cityCode} value={cityCode}>
                {city}, {country} · {timeZone}
              </option>
            ))}
          </select>
        </div>
        <div className="event-admin-form__dates">
          <div className="event-admin-form__field">
            <label htmlFor={id + '-start'}>Start date</label>
            <input
              id={id + '-start'}
              type="date"
              name="startDate"
              defaultValue={event?.startDate}
              required
            />
          </div>
          <div className="event-admin-form__field">
            <label htmlFor={id + '-end'}>End date</label>
            <input
              id={id + '-end'}
              type="date"
              name="endDate"
              defaultValue={event?.endDate}
              required
            />
          </div>
        </div>
        {error && <p role="alert">{error}</p>}
        <button type="submit">{saving ? 'Saving…' : 'Save event'}</button>
      </fieldset>
    </form>
  );
}
