import { Fragment, useState } from 'react';
import type { FormEvent } from 'react';
import type { PortalPageProps } from '../../app/App';
import { ProviderResults } from './ProviderResults';
import {
  amenities,
  categories,
  localCities,
  parseLocalSearchHref,
  readStayForm,
  roomTypes,
  searchHref,
  searchParams,
} from './searchCriteria';
import type { SearchCriteria } from './searchCriteria';
import './searchPages.css';

function StayForm({
  initial,
  onSearch,
  withFilters = false,
}: {
  initial?: SearchCriteria;
  onSearch: (href: string) => void;
  withFilters?: boolean;
}) {
  const [dateError, setDateError] = useState(false);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const parsed = readStayForm(new FormData(event.currentTarget), initial);
    setDateError(
      parsed.kind === 'invalid' &&
        (parsed.field === 'checkInDate' || parsed.field === 'checkOutDate'),
    );
    if (parsed.kind === 'valid') onSearch(searchHref(parsed.criteria));
  }

  return (
    <form
      className="discovery-stay-form"
      onSubmit={submit}
      onChange={() => setDateError(false)}
    >
      <div className="discovery-stay-form__fields">
        <label>
          City
          <select
            className="rs-field"
            name="cityCode"
            defaultValue={initial?.cityCode ?? ''}
            required
          >
            <option value="" disabled>
              Choose a city
            </option>
            {localCities.map(({ city, cityCode }) => (
              <option key={cityCode} value={cityCode}>
                {city}
              </option>
            ))}
          </select>
        </label>
        <label>
          Check-in
          <input
            className="rs-field"
            name="checkInDate"
            type="date"
            defaultValue={initial?.checkInDate}
            aria-invalid={dateError || undefined}
            aria-describedby={dateError ? 'discovery-date-error' : undefined}
          />
        </label>
        <label>
          Check-out
          <input
            className="rs-field"
            name="checkOutDate"
            type="date"
            defaultValue={initial?.checkOutDate}
            aria-invalid={dateError || undefined}
            aria-describedby={dateError ? 'discovery-date-error' : undefined}
          />
        </label>
        <label>
          Adults
          <input
            className="rs-field"
            name="adults"
            type="number"
            min="1"
            max="30"
            defaultValue={initial?.adults ?? 2}
            required
          />
        </label>
        <label>
          Children
          <input
            className="rs-field"
            name="children"
            type="number"
            min="0"
            max="30"
            defaultValue={initial?.children ?? 0}
            required
          />
        </label>
        <label>
          Rooms
          <input
            className="rs-field"
            name="roomQuantity"
            type="number"
            min="1"
            max="20"
            defaultValue={initial?.roomQuantity ?? 1}
            required
          />
        </label>
      </div>
      {withFilters && <SearchFilters initial={initial} />}
      {dateError && (
        <p
          id="discovery-date-error"
          className="rs-status rs-status--error"
          role="alert"
        >
          Choose both dates and make check-out later than check-in.
        </p>
      )}
      <button className="rs-button rs-button--primary" type="submit">
        Search
      </button>
    </form>
  );
}

const filterGroups = [
  { name: 'roomTypes', label: 'Room type', options: roomTypes },
  { name: 'categories', label: 'Provider category', options: categories },
  { name: 'amenities', label: 'Amenities', options: amenities },
] as const;

const filterLabels: Record<string, string> = {
  BUNK_BED: 'Bunk bed',
  SINGLE_TWIN_BED: 'Single or twin bed',
  DOUBLE_BED: 'Double bed',
  RESORT: 'Resort',
  HOTEL: 'Hotel',
  MOTEL_HOSTEL: 'Motel or hostel',
  HOMESTAY: 'Homestay',
  FREE_WIFI: 'Wi-Fi',
  KITCHEN: 'Kitchen',
  WASHING_MACHINE: 'Washing machine',
  PETS_ALLOWED: 'Pets allowed',
};

function SearchFilters({ initial }: { initial?: SearchCriteria }) {
  const hasFilters = Boolean(
    initial &&
    (initial.q || filterGroups.some(({ name }) => initial[name].length > 0)),
  );
  return (
    <details className="discovery-filters" open={hasFilters || undefined}>
      <summary>Search filters</summary>
      <label className="discovery-filters__name">
        Provider name
        <input
          className="rs-field"
          name="q"
          type="search"
          maxLength={100}
          defaultValue={initial?.q}
        />
      </label>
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
                  defaultChecked={initial?.[name].some(
                    (selected) => selected === value,
                  )}
                />
                {filterLabels[value]}
              </label>
            ))}
          </fieldset>
        ))}
      </div>
    </details>
  );
}

export function DiscoveryHome({ href, navigate }: PortalPageProps) {
  const parsed = parseLocalSearchHref(href);
  return (
    <section className="portal-page">
      <h1>Find a stay</h1>
      <StayForm
        key={href}
        initial={parsed.kind === 'valid' ? parsed.criteria : undefined}
        onSearch={(destination) => {
          // The Home history entry also needs the criteria when the customer goes Back.
          navigate(destination.replace('/search?', '/?'), true);
          navigate(destination);
        }}
      />
    </section>
  );
}

export function DiscoverySearch({ href, navigate }: PortalPageProps) {
  const parsed = parseLocalSearchHref(href);
  return (
    <section className="portal-page">
      <h1>Search</h1>
      {parsed.kind === 'invalid' && (
        <p className="rs-status rs-status--error" role="alert">
          This search link has invalid criteria. Enter your stay details to
          search again.
        </p>
      )}
      <Fragment key={href}>
        <StayForm
          initial={parsed.kind === 'valid' ? parsed.criteria : undefined}
          onSearch={navigate}
          withFilters
        />
        {parsed.kind === 'valid' && (
          <ProviderResults query={searchParams(parsed.criteria).toString()} />
        )}
      </Fragment>
    </section>
  );
}
