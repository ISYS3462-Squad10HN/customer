import { Fragment, useRef, useState } from 'react';
import type { FormEvent, Ref } from 'react';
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
import './discoveryHome.css';

function StayForm({
  cityRef,
  arrivalRef,
  initial,
  onSearch,
  withFilters = false,
}: {
  cityRef?: Ref<HTMLSelectElement>;
  arrivalRef?: Ref<HTMLInputElement>;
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
            ref={cityRef}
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
            ref={arrivalRef}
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
        {withFilters ? 'Search' : 'Search stays'}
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

export function openHomeSearch(
  destination: string,
  navigate: PortalPageProps['navigate'],
) {
  // Restore the submitted stay when the visitor goes Back from Search.
  navigate(destination.replace('/search?', '/?'), true);
  navigate(destination);
}

export function DiscoveryHome({ href, navigate }: PortalPageProps) {
  const parsed = parseLocalSearchHref(href);
  const citySelect = useRef<HTMLSelectElement>(null);
  const arrival = useRef<HTMLInputElement>(null);

  function chooseCity(cityCode: string) {
    if (citySelect.current) citySelect.current.value = cityCode;
    arrival.current?.focus();
  }

  return (
    <section className="discovery-home">
      <div className="discovery-hero">
        <div className="discovery-hero__content">
          <h1>
            Find a stay in <em>Tokyo or Seoul</em>
          </h1>
          <p>Choose your dates and guests to compare rooms for your stay.</p>
          <StayForm
            cityRef={citySelect}
            arrivalRef={arrival}
            key={href}
            initial={parsed.kind === 'valid' ? parsed.criteria : undefined}
            onSearch={(destination) => openHomeSearch(destination, navigate)}
          />
        </div>
        <picture className="discovery-hero__photo">
          <source
            media="(max-width: 47.99rem)"
            srcSet="/discovery/home/arrival-wide-480.webp 480w, /discovery/home/arrival-wide-960.webp 960w"
            sizes="92vw"
          />
          <img
            src="/discovery/home/arrival-768.webp"
            srcSet="/discovery/home/arrival-768.webp 768w, /discovery/home/arrival-1120.webp 1120w"
            sizes="(min-width: 72rem) 560px, 46vw"
            width="1120"
            height="1400"
            alt=""
            fetchPriority="high"
          />
        </picture>
      </div>
      <h2>Choose a city</h2>
      <div className="discovery-cities">
        {localCities.map(({ city, cityCode, country }) => {
          const photo = '/discovery/destinations/' + city.toLowerCase();
          return (
            <button
              type="button"
              key={cityCode}
              onClick={() => chooseCity(cityCode)}
            >
              <img
                src={photo + '-640.webp'}
                srcSet={photo + '-360.webp 360w, ' + photo + '-640.webp 640w'}
                sizes="(max-width: 36rem) 92vw, (min-width: 72rem) 532px, 45vw"
                loading="lazy"
                width="640"
                height="480"
                alt=""
              />
              <span>
                {city}
                <small>{country === 'JP' ? 'Japan' : 'South Korea'}</small>
              </span>
              <span aria-hidden="true">↗</span>
            </button>
          );
        })}
      </div>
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
