import { useRef, useState, useLayoutEffect } from 'react';
import { useDialog } from '../../shared/headless/useDialog';
import type { StayCriteria } from './searchCriteria';
import './dateRange.css';
import { marketFor } from './destinations';
import { localStayNightLimit, stayTooLong } from './stayFeedback';

const format = (options: Intl.DateTimeFormatOptions) =>
  new Intl.DateTimeFormat('en-GB', { ...options, timeZone: 'UTC' });
const full = format({ dateStyle: 'full' });
const brief = format({ day: 'numeric', month: 'short', year: 'numeric' });
const monthTitle = format({ year: 'numeric', month: 'long' });
const dayMs = 86400000;
const iso = (n: number) => new Date(n).toISOString().slice(0, 10);
const zones: Record<string, string> = {
  JP: 'Asia/Tokyo',
  KR: 'Asia/Seoul',
  VN: 'Asia/Ho_Chi_Minh',
};
export function localToday(cityCode = 'JP-TYO', now = new Date()) {
  const timeZone =
    marketFor(cityCode)?.timeZone ?? zones[cityCode.slice(0, 2)] ?? 'UTC';
  return new Intl.DateTimeFormat('sv-SE', { timeZone }).format(now);
}
export function suggestedNight(now: Date, cityCode?: string) {
  const today = localToday(cityCode, now);
  return {
    today,
    arrival: iso(Date.parse(today) + dayMs),
    departure: iso(Date.parse(today) + 2 * dayMs),
  };
}
type Dates = { arrival: string; departure: string };
type Props = {
  stay?: StayCriteria;
  cityCode?: string;
  action?: string;
  name?: string;
  onApply?: (dates: Dates) => void;
  onChange?: () => void;
};
export function DateRange({
  stay,
  cityCode = stay?.cityCode,
  action,
  name,
  onApply,
  onChange,
}: Props) {
  const { dialogProps, openDialog, closeDialog, titleId } = useDialog();
  const [dates, setDates] = useState({
    arrival: stay?.checkInDate ?? '',
    departure: stay?.checkOutDate ?? '',
  });
  const [draft, setDraft] = useState<Dates>();
  const [end, setEnd] = useState(false);
  const [cursor, setCursor] = useState('');
  const [hover, setHover] = useState('');
  const dayRef = useRef<HTMLButtonElement>(null);
  const focusDay = useRef(false);
  useLayoutEffect(() => {
    if (focusDay.current) {
      dayRef.current?.focus({ preventScroll: true });
      focusDay.current = false;
    }
  }, [cursor, draft]);
  const today = localToday(cityCode);
  function show(trigger: HTMLButtonElement, checkout = false) {
    const initial =
      onApply && !dates.arrival ? suggestedNight(new Date(), cityCode) : dates;
    const valid =
      initial.arrival >= today ? initial : { arrival: '', departure: '' };
    setDraft(valid);
    setEnd(checkout && !!valid.arrival);
    setHover('');
    setCursor((checkout && valid.departure) || valid.arrival || today);
    focusDay.current = true;
    openDialog(trigger);
  }
  function apply(next: Dates) {
    closeDialog();
    setDraft(undefined);
    setDates(next);
    onChange?.();
    onApply?.(next);
  }
  function move(days: number) {
    focusDay.current = true;
    const key = iso(Date.parse(cursor) + days * dayMs);
    setCursor(key < today ? today : key);
  }
  function shift(step: number, focus = false) {
    const day = new Date(cursor);
    const last = new Date(
      Date.UTC(day.getUTCFullYear(), day.getUTCMonth() + step + 1, 0),
    );
    last.setUTCDate(Math.min(last.getUTCDate(), day.getUTCDate()));
    const key = iso(last.getTime());
    focusDay.current = focus;
    setCursor(key < today ? today : key);
    setHover('');
  }
  const label = dates.arrival ? 'Change dates' : 'Choose dates';
  const month = cursor.slice(0, 7);
  const start = Date.parse(month + '-01');
  const base = new Date(start);
  const length = new Date(
    Date.UTC(base.getUTCFullYear(), base.getUTCMonth() + 1, 0),
  ).getUTCDate();
  const nights = draft?.departure
    ? (Date.parse(draft.departure) - Date.parse(draft.arrival)) / dayMs
    : 0;
  const limit = localStayNightLimit(cityCode);
  const tooLong = limit !== undefined && nights > limit;
  return (
    <>
      {onApply ? (
        <button
          type="button"
          className={
            'rs-button date-action' +
            (dates.arrival ? '' : ' rs-button--primary')
          }
          aria-haspopup="dialog"
          aria-label={label + ' for ' + name}
          onClick={(e) => show(e.currentTarget)}
        >
          {label}
        </button>
      ) : (
        (['arrival', 'departure'] as const).map((key, i) => (
          <button
            key={key}
            type="button"
            className="date-launch"
            aria-haspopup="dialog"
            onClick={(e) => show(e.currentTarget, i === 1)}
          >
            {i ? 'Check-out' : 'Check-in'}
            <span>
              {dates[key]
                ? dates[key].split('-').reverse().join('/')
                : 'dd/mm/yyyy'}
            </span>
          </button>
        ))
      )}
      {!onApply && (
        <>
          <input type="hidden" name="checkInDate" value={dates.arrival} />
          <input type="hidden" name="checkOutDate" value={dates.departure} />
        </>
      )}
      <dialog
        className="range-dialog"
        {...dialogProps}
        onClose={() => setDraft(undefined)}
      >
        {draft && (
          <>
            <div className="range-top">
              <h2 id={titleId}>
                {name ? 'Dates for ' + name : 'Choose your stay'}
              </h2>
              <button type="button" className="rs-button" onClick={closeDialog}>
                Cancel
              </button>
            </div>
            <div className="range-pair">
              {(['arrival', 'departure'] as const).map((key, i) => (
                <button
                  key={key}
                  type="button"
                  aria-pressed={end === !!i}
                  disabled={!!i && !draft.arrival}
                  onClick={() => {
                    setEnd(!!i);
                    setCursor(draft[key] || draft.arrival || today);
                  }}
                >
                  {i ? 'Check-out' : 'Check-in'}
                  <strong>
                    {draft[key]
                      ? brief.format(new Date(draft[key]))
                      : 'Select date'}
                  </strong>
                </button>
              ))}
            </div>
            <div className="month-nav">
              <button
                type="button"
                disabled={month === today.slice(0, 7)}
                aria-label="Previous month"
                onClick={() => shift(-1)}
              >
                ‹
              </button>
              <strong aria-live="polite">{monthTitle.format(base)}</strong>
              <button
                type="button"
                aria-label="Next month"
                onClick={() => shift(1)}
              >
                ›
              </button>
            </div>
            <div className="range-grid" onMouseLeave={() => setHover('')}>
              {['Mo', 'Tu', 'We', 'Th', 'Fr', 'Sa', 'Su'].map((text) => (
                <small key={text}>{text}</small>
              ))}
              {Array.from({ length }, (_, index) => {
                const date = iso(start + index * dayMs);
                const chosen =
                  date === draft.arrival || date === draft.departure;
                const within =
                  date > draft.arrival &&
                  date <
                    (end && hover > draft.arrival ? hover : draft.departure);
                return (
                  <button
                    type="button"
                    key={date}
                    data-date={date}
                    ref={cursor === date ? dayRef : undefined}
                    tabIndex={cursor === date ? 0 : -1}
                    style={
                      index === 0
                        ? { gridColumnStart: ((base.getUTCDay() + 6) % 7) + 1 }
                        : undefined
                    }
                    aria-label={full.format(new Date(date))}
                    aria-current={date === today ? 'date' : undefined}
                    disabled={date < today}
                    aria-pressed={chosen}
                    data-between={within || undefined}
                    onMouseEnter={() => setHover(date)}
                    onKeyDown={(e) => {
                      const offsets: Record<string, number> = {
                        ArrowLeft: -1,
                        ArrowRight: 1,
                        ArrowUp: -7,
                        ArrowDown: 7,
                      };
                      if (e.key === 'PageUp' || e.key === 'PageDown') {
                        e.preventDefault();
                        shift(e.key === 'PageUp' ? -1 : 1, true);
                      } else if (offsets[e.key]) {
                        e.preventDefault();
                        setHover('');
                        move(offsets[e.key]!);
                      }
                    }}
                    onClick={() => {
                      setHover('');
                      setCursor(date);
                      if (end && date > draft.arrival) {
                        setDraft({ ...draft, departure: date });
                        setEnd(false);
                      } else {
                        setDraft({ arrival: date, departure: '' });
                        setEnd(true);
                      }
                    }}
                  >
                    {index + 1}
                  </button>
                );
              })}
            </div>
            <div className="range-bottom">
              <div>
                {tooLong && (
                  <p role="alert" className="rs-status rs-status--error">
                    {stayTooLong}
                  </p>
                )}
                <strong role="status">
                  {nights
                    ? nights + (nights === 1 ? ' night' : ' nights')
                    : end
                      ? 'Select check-out'
                      : 'Select check-in'}
                </strong>
                {!onApply && (
                  <button
                    type="button"
                    className="clear-range"
                    onClick={() => apply({ arrival: '', departure: '' })}
                  >
                    Clear dates
                  </button>
                )}
              </div>
              <button
                type="button"
                className="rs-button rs-button--primary"
                disabled={!nights || tooLong}
                onClick={() => apply(draft)}
              >
                {action ?? 'Apply dates'}
              </button>
            </div>
          </>
        )}
      </dialog>
    </>
  );
}
