import { signInHref } from '../../app/routes';
import { followPortalLink } from '../../app/navigation';
import { useEffect, useId, useRef, useState } from 'react';
import type { FormEventHandler } from 'react';
import type { EventFormError, EventMarket, EventWrite } from './eventWrite';
import { useEventAdminActions } from './useEventAdminActions';
import './event-admin-form.css';

type EventAdminFormProps = {
  event?: EventWrite & { eventId?: string };
  recovery?: 'unknown' | 'signed-out' | 'forbidden' | 'missing';
  markets: readonly EventMarket[];
  onSubmit: FormEventHandler<HTMLFormElement>;
  error?: string | EventFormError;
  saving?: boolean;
  conflict?: { reloadLatest: () => void; reloading?: boolean };
  onRemove?: () => void;
  removing?: boolean;
  showHeading?: boolean;
};

export function EventAdminForm({
  event,
  markets,
  onSubmit,
  error,
  recovery,
  saving = false,
  conflict,
  onRemove,
  removing = false,
  showHeading = true,
}: EventAdminFormProps) {
  const id = useId();
  const form = useRef<HTMLFormElement>(null);
  const [market, setMarket] = useState(event?.cityCode ?? '');
  const missingMarket =
    market !== '' && !markets.some(({ cityCode }) => cityCode === market);
  const invalidField = typeof error === 'object' ? error.field : undefined;
  useEffect(() => {
    if (invalidField) {
      form.current
        ?.querySelector<HTMLElement>('[aria-invalid="true"]')
        ?.focus();
    }
  }, [error, invalidField]);

  function validation(field: EventFormError['field']) {
    if (invalidField === field) {
      return { 'aria-invalid': true, 'aria-describedby': id + '-error' };
    }
    return {};
  }
  const recoveryLink = useRef<HTMLAnchorElement>(null);
  useEffect(() => {
    if (recovery) recoveryLink.current?.focus();
  }, [recovery]);
  const busy = saving || removing;
  const blocked = busy || Boolean(conflict || recovery);
  const {
    dialogProps,
    titleId,
    submit,
    askToRemove,
    closeDialog,
    confirmRemoval,
  } = useEventAdminActions({ blocked, onSubmit, onRemove });

  return (
    <>
      <form
        ref={form}
        className="rs-stay rs-stay-content event-admin-form"
        onSubmit={submit}
      >
        <header
          className={
            showHeading ? 'rs-stay-heading' : 'event-admin-form__navigation'
          }
        >
          {showHeading && (
            <h1>{event ? 'Edit regional event' : 'Create regional event'}</h1>
          )}
          <a
            ref={recovery === 'signed-out' ? undefined : recoveryLink}
            className="rs-button"
            href="/admin/events"
            onClick={(e) => followPortalLink(e, '/admin/events')}
          >
            {recovery === 'unknown'
              ? 'Check event list'
              : 'Manage regional events'}
          </a>
        </header>
        {recovery && (
          <p className="rs-status rs-status--error" role="alert">
            {recovery === 'unknown' &&
              'We could not confirm whether the event was created. Check the event list before creating another event.'}
            {recovery === 'signed-out' && (
              <>
                Your session has ended.{' '}
                <a
                  ref={recoveryLink}
                  href={signInHref(
                    event?.eventId
                      ? '/admin/events/' + event.eventId + '/edit'
                      : '/admin/events/new',
                  )}
                >
                  Sign in
                </a>{' '}
                to continue.
              </>
            )}
            {recovery === 'forbidden' &&
              'An administrator account is required to manage events.'}
            {recovery === 'missing' && 'This event is no longer available.'}
          </p>
        )}
        <fieldset
          disabled={busy || Boolean(recovery)}
          className="rs-stay-panel"
        >
          <legend>Event details</legend>
          <div className="event-admin-form__field">
            <label htmlFor={id + '-name'}>Event name</label>
            <input
              className="rs-field"
              id={id + '-name'}
              name="name"
              {...validation('name')}
              defaultValue={event?.name}
              required
            />
          </div>
          <div className="event-admin-form__field">
            <label htmlFor={id + '-description'}>Description</label>
            <textarea
              className="rs-field"
              id={id + '-description'}
              name="description"
              {...validation('description')}
              rows={4}
              defaultValue={event?.description}
            />
          </div>
          <div className="event-admin-form__field">
            <label htmlFor={id + '-market'}>Market</label>
            <select
              className="rs-field"
              id={id + '-market'}
              name="cityCode"
              {...validation('cityCode')}
              value={missingMarket ? '' : market}
              onChange={(e) => setMarket(e.currentTarget.value)}
              required
            >
              <option value="" disabled>
                {missingMarket ? 'Market unavailable' : 'Select a market'}
              </option>
              {markets.map(({ cityCode, city, country, timeZone }) => (
                <option key={cityCode} value={cityCode}>
                  {city}, {country} · {timeZone} · {cityCode}
                </option>
              ))}
            </select>
          </div>
          <div className="event-admin-form__dates">
            <div className="event-admin-form__field">
              <label htmlFor={id + '-start'}>Start date</label>
              <input
                className="rs-field"
                id={id + '-start'}
                type="date"
                name="startDate"
                {...validation('startDate')}
                defaultValue={event?.startDate}
                required
              />
            </div>
            <div className="event-admin-form__field">
              <label htmlFor={id + '-end'}>End date</label>
              <input
                className="rs-field"
                id={id + '-end'}
                type="date"
                name="endDate"
                {...validation('endDate')}
                defaultValue={event?.endDate}
                required
              />
            </div>
          </div>
          {error && (
            <p
              className="rs-status rs-status--error"
              id={id + '-error'}
              role="alert"
            >
              {typeof error === 'string' ? error : error.error}
            </p>
          )}
          {conflict && (
            <div className="event-admin-form__conflict">
              <p className="rs-status rs-status--error" role="alert">
                The event may have changed. Reload the latest version before
                saving again.
              </p>
              <button
                className="rs-button"
                type="button"
                onClick={conflict.reloadLatest}
                disabled={conflict.reloading}
              >
                {conflict.reloading ? 'Reloading…' : 'Reload latest event'}
              </button>
            </div>
          )}
          <div className="rs-stay-actions">
            <button
              className="rs-button rs-button--primary"
              type="submit"
              disabled={blocked}
            >
              {saving ? 'Saving…' : 'Save event'}
            </button>
            {event && onRemove && (
              <button
                className="rs-button rs-button--danger"
                type="button"
                disabled={Boolean(conflict)}
                onClick={askToRemove}
              >
                {removing ? 'Removing…' : 'Remove event'}
              </button>
            )}
          </div>
        </fieldset>
      </form>
      {event && onRemove && (
        <dialog
          {...dialogProps}
          className="rs-stay rs-stay-content rs-stay-panel event-admin-dialog"
        >
          <h2 className="rs-stay-title" id={titleId}>
            Remove {event.name}?
          </h2>
          <p>This event will no longer be available to customers.</p>
          <div className="rs-stay-actions">
            <button className="rs-button" type="button" onClick={closeDialog}>
              Keep event
            </button>
            <button
              className="rs-button rs-button--danger"
              type="button"
              disabled={blocked}
              onClick={confirmRemoval}
            >
              Confirm removal
            </button>
          </div>
        </dialog>
      )}
    </>
  );
}
