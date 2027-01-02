import { useLayoutEffect, useRef, useState, type FormEvent } from 'react';
import { useDialog } from '../../shared/headless/useDialog';
import type { RoomSelection } from '../discovery/roomList';
import type { StayCriteria } from '../discovery/searchCriteria';
import { roomsExceedGuests } from '../discovery/stayFeedback';

export type StayEdits = Partial<
  Pick<
    StayCriteria,
    'checkInDate' | 'checkOutDate' | 'adults' | 'children' | 'roomQuantity'
  >
>;

const counts = [
  { key: 'adults', label: 'Adults', min: 1, max: 30 },
  { key: 'children', label: 'Children', min: 0, max: 30 },
  { key: 'roomQuantity', label: 'Rooms', min: 1, max: 20 },
] as const;

export function GuestEditor({
  selection,
  roomName,
  onSave,
}: {
  selection: RoomSelection;
  roomName?: string;
  onSave: (changes: StayEdits) => void;
}) {
  const { titleId, dialogProps, openDialog, closeDialog } = useDialog();
  const [open, setOpen] = useState(false);
  const [problem, setProblem] = useState(false);
  const first = useRef<HTMLInputElement>(null);
  useLayoutEffect(() => {
    if (open) first.current?.focus();
  }, [open]);
  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    if (!form.reportValidity()) return;
    const data = new FormData(form);
    const adults = Number(data.get('adults'));
    const children = Number(data.get('children'));
    const roomQuantity = Number(data.get('roomQuantity'));
    if (roomQuantity > adults + children) {
      setProblem(true);
      (form.elements.namedItem('roomQuantity') as HTMLInputElement).focus();
      return;
    }
    closeDialog();
    onSave({ adults, children, roomQuantity });
  }
  return (
    <>
      <button
        type="button"
        aria-haspopup="dialog"
        className="rs-button checkout-secondary"
        onClick={(event) => {
          setOpen(true);
          setProblem(false);
          openDialog(event.currentTarget);
        }}
      >
        Edit guests and rooms
      </button>
      <dialog
        {...dialogProps}
        className="range-dialog checkout-party-dialog"
        onClose={() => setOpen(false)}
      >
        {open && (
          <form onSubmit={save}>
            <p className="checkout-eyebrow">Your selected room</p>
            <h2 id={titleId}>Edit guests and rooms</h2>
            <p>
              {roomName || 'Your room'} and your dates stay selected. We’ll
              check the new price before you pay.
            </p>
            <div className="checkout-count-fields">
              {counts.map(({ key, label, min, max }) => (
                <label key={key}>
                  {label}
                  <input
                    className="rs-field"
                    ref={key === 'adults' ? first : undefined}
                    type="number"
                    inputMode="numeric"
                    name={key}
                    required
                    min={min}
                    max={max}
                    step={1}
                    defaultValue={selection.criteria[key]}
                    aria-invalid={
                      key === 'roomQuantity' && problem ? true : undefined
                    }
                    aria-describedby={
                      key === 'roomQuantity' && problem
                        ? titleId + '-error'
                        : undefined
                    }
                    onChange={() => setProblem(false)}
                  />
                </label>
              ))}
            </div>
            {problem && (
              <p id={titleId + '-error'} role="alert">
                {roomsExceedGuests}
              </p>
            )}
            <div className="checkout-stage-actions">
              <button
                type="button"
                className="rs-button checkout-secondary"
                onClick={closeDialog}
              >
                Cancel
              </button>
              <button type="submit" className="rs-button rs-button--primary">
                Save guests and rooms
              </button>
            </div>
          </form>
        )}
      </dialog>
    </>
  );
}
