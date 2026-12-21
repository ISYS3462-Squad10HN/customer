import { useState, useSyncExternalStore } from 'react';
import type { FormEvent } from 'react';
import { useDialog } from '../../shared/headless/useDialog';
import type { SearchCriteria } from './searchCriteria';
import {
  fullTextAvailable,
  readFilterForm,
  searchHref,
} from './searchCriteria';
import {
  activeFilters,
  clearFilters,
  filterGroups,
  filterLabels,
  removeFilter,
} from './filterCriteria';

type FilterProps = {
  criteria: SearchCriteria;
  onSearch: (href: string) => void;
};

function subscribe(onChange: () => void) {
  const screen = window.matchMedia('(max-width: 47.99rem)');
  screen.addEventListener('change', onChange);
  return () => screen.removeEventListener('change', onChange);
}

export function SearchFilters({ criteria, onSearch }: FilterProps) {
  const mobile = useSyncExternalStore(
    subscribe,
    () => window.matchMedia('(max-width: 47.99rem)').matches,
    () => false,
  );
  const { dialogProps, titleId, openDialog, closeDialog } = useDialog();
  const [cleared, setCleared] = useState(false);
  const draft = cleared ? clearFilters(criteria) : criteria;
  const count = activeFilters(criteria).length;

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const result = readFilterForm(new FormData(event.currentTarget), criteria);
    if (result.kind === 'valid') {
      closeDialog();
      onSearch(searchHref(result.criteria));
    }
  }

  const form = (
    <form className="discovery-filters" onSubmit={apply}>
      <div className="discovery-filter-title">
        <h2 id={titleId}>Filters{count > 0 && ' (' + count + ')'}</h2>
        {mobile && (
          <button type="button" className="rs-button" onClick={closeDialog}>
            Cancel
          </button>
        )}
      </div>
      <div key={String(cleared)}>
        <label className="discovery-filters__name">
          {fullTextAvailable(criteria.country)
            ? 'Search terms'
            : 'Provider name'}
          <input
            className="rs-field"
            name="q"
            type="search"
            maxLength={100}
            defaultValue={draft.q ?? ''}
          />
        </label>
        {fullTextAvailable(criteria.country) && (
          <label className="rs-choice">
            <input
              type="checkbox"
              name="matchMode"
              value="FULL_TEXT_V1"
              defaultChecked={draft.matchMode === 'FULL_TEXT_V1'}
            />
            Search beyond provider names, including rooms and amenities
          </label>
        )}
        <div className="discovery-filters__choices">
          {filterGroups.map(({ name, label, options }) => (
            <fieldset key={name}>
              <legend>{label}</legend>
              {options.map((value) => (
                <label className="rs-choice" key={value}>
                  <input
                    type="checkbox"
                    name={name}
                    value={value}
                    defaultChecked={draft[name].some(
                      (selected) => selected === value,
                    )}
                  />
                  {filterLabels[value]}
                </label>
              ))}
            </fieldset>
          ))}
        </div>
      </div>
      <div className="discovery-filter-actions">
        <button type="submit" className="rs-button rs-button--primary">
          Apply filters
        </button>
        <button
          type="button"
          className="rs-button"
          onClick={(event) => {
            event.currentTarget.form?.reset();
            setCleared(true);
          }}
        >
          Clear filters
        </button>
      </div>
    </form>
  );
  if (!mobile) return <aside>{form}</aside>;
  return (
    <>
      <button
        type="button"
        className="rs-button discovery-filter-trigger"
        aria-haspopup="dialog"
        onClick={(event) => openDialog(event.currentTarget)}
      >
        Filters{count > 0 && ' (' + count + ')'}
      </button>
      <dialog
        className="discovery-filter-dialog"
        {...dialogProps}
        onClose={(event) => {
          event.currentTarget.querySelector('form')?.reset();
          setCleared(false);
        }}
      >
        {form}
      </dialog>
    </>
  );
}

export function AppliedFilters({ criteria, onSearch }: FilterProps) {
  const filters = activeFilters(criteria);
  if (!filters.length) return null;
  return (
    <ul className="discovery-chips" aria-label="Applied filters">
      {filters.map(({ name, value, label }) => (
        <li key={name + value}>
          <button
            className="rs-button"
            type="button"
            aria-label={'Remove ' + label}
            onClick={() => {
              const result = removeFilter(criteria, name, value);
              if (result.kind === 'valid')
                onSearch(searchHref(result.criteria));
            }}
          >
            {label} <span aria-hidden="true">×</span>
          </button>
        </li>
      ))}
    </ul>
  );
}
