import { useState } from 'react';
import { createRoot } from 'react-dom/client';
import { useDialog } from '../../src/shared/headless/useDialog';
import { useMultiSelect } from '../../src/shared/headless/useMultiSelect';
import '../../src/shared/ui/styles.css';
import '../../src/shared/ui/stay-page.css';
import './styles.css';

const amenities = ['Wi-Fi', 'Kitchen', 'Parking'];
const feedbackOptions = ['Quick check-in', 'Helpful staff', 'Quiet room'];

function SearchFiltersExample() {
  const dialog = useDialog();
  const [city, setCity] = useState('Tokyo');
  const [appliedAmenities, setAppliedAmenities] = useState<string[]>([]);
  const [draftCity, setDraftCity] = useState(city);
  const [draftAmenities, setDraftAmenities] = useState(appliedAmenities);
  const selection = useMultiSelect({ value: draftAmenities, onChange: setDraftAmenities });

  return (
    <section aria-labelledby="search-heading">
      <h2 id="search-heading">Room search</h2>
      <p role="status">Searching in {city}{appliedAmenities.length > 0 && ` with ${appliedAmenities.join(', ')}`}.</p>
      <button
        className="rs-button rs-button--primary"
        type="button"
        onClick={(event) => {
          setDraftCity(city);
          setDraftAmenities(appliedAmenities);
          dialog.openDialog(event.currentTarget);
        }}
      >
        Filters
      </button>
      <dialog {...dialog.dialogProps} className="example-dialog example-dialog--filters">
        <form
          onSubmit={(event) => {
            event.preventDefault();
            setCity(draftCity.trim());
            setAppliedAmenities(draftAmenities);
            dialog.closeDialog();
          }}
        >
          <h2 id={dialog.titleId}>Search filters</h2>
          <label className="example-field">
            City
            <input
              className="rs-field"
              required
              pattern=".*\S.*"
              value={draftCity}
              onChange={(event) => setDraftCity(event.currentTarget.value)}
            />
          </label>
          <fieldset>
            <legend>Amenities</legend>
            {amenities.map((amenity) => (
              <label key={amenity} className="rs-choice">
                <input {...selection.getOptionProps(amenity)} />
                {amenity}
              </label>
            ))}
          </fieldset>
          <div className="example-actions">
            <button type="button" className="rs-button" onClick={dialog.closeDialog}>Keep current filters</button>
            <button type="submit" className="rs-button rs-button--primary">Apply filters</button>
          </div>
        </form>
      </dialog>
    </section>
  );
}

function CancellationExample() {
  const dialog = useDialog();
  const [requested, setRequested] = useState(false);

  return (
    <section aria-labelledby="booking-heading">
      <h2 id="booking-heading">Booking</h2>
      <p role="status">{requested ? 'Cancellation requested in this example.' : 'Reservation confirmed.'}</p>
      <button
        className="rs-button"
        type="button"
        onClick={(event) => dialog.openDialog(event.currentTarget)}
      >
        Request cancellation
      </button>
      <dialog {...dialog.dialogProps} className="example-dialog">
        <h2 id={dialog.titleId}>Request booking cancellation?</h2>
        <p>The provider decides the outcome after receiving the request.</p>
        <div className="example-actions">
          <button type="button" className="rs-button" onClick={dialog.closeDialog}>Keep booking</button>
          <button
            type="button"
            className="rs-button rs-button--danger"
            onClick={() => {
              setRequested(true);
              dialog.closeDialog();
            }}
          >
            Confirm request
          </button>
        </div>
      </dialog>
    </section>
  );
}

function ReviewFeedbackExample() {
  const [feedback, setFeedback] = useState<string[]>([]);
  const selection = useMultiSelect({ value: feedback, onChange: setFeedback, maxSelected: 2 });

  return (
    <section aria-labelledby="review-heading">
      <h2 id="review-heading">Review feedback</h2>
      <fieldset aria-describedby="feedback-limit">
        <legend>Sample feedback group</legend>
        <div className="example-feedback">
          {feedbackOptions.map((option) => (
            <label key={option} className="rs-choice">
              <input {...selection.getOptionProps(option)} />
              {option}
            </label>
          ))}
        </div>
        <p id="feedback-limit" role="status">
          Choose up to two. {feedback.length} selected.{selection.atLimit && ' Deselect an option to choose another.'}
        </p>
      </fieldset>
    </section>
  );
}

function HeadlessUiExamples() {
  return (
    <main className="rs-stay ui-examples">
      <header className="rs-stay-heading">
        <h1>RoomScanner UI examples</h1>
        <p>Local examples with sample data.</p>
      </header>
      <div className="example-grid">
        <SearchFiltersExample />
        <CancellationExample />
      </div>
      <ReviewFeedbackExample />
      <section aria-labelledby="status-heading">
        <h2 id="status-heading">Screen states</h2>
        <div className="example-grid">
          <p className="rs-status" role="status">Loading rooms…</p>
          <p className="rs-status" role="status">No rooms found.</p>
          <p className="rs-status rs-status--error" role="status">Search unavailable. Please try again.</p>
        </div>
      </section>
    </main>
  );
}

const root = document.getElementById('root');
if (!root) {
  throw new Error('UI examples root is missing');
}

createRoot(root).render(<HeadlessUiExamples />);
