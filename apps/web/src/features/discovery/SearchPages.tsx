import { useRef, useState } from 'react';
import type { FormEvent, Ref } from 'react';
import type { PortalPageProps } from '../../app/App';
import { ProviderResults } from './ProviderResults';
import {
  localCities,
  parseLocalSearchHref,
  readStayForm,
  searchHref,
  searchParams,
} from './searchCriteria';
import type { SearchCriteria } from './searchCriteria';
import { AppliedFilters, SearchFilters } from './SearchFilters';
import { clearFilters, staySummary } from './filterCriteria';
import './searchPages.css';
import './discoveryHome.css';

function StayForm({
  cityRef,
  initial,
  onSearch,
  onCancel,
}: {
  cityRef?: Ref<HTMLSelectElement>;
  initial?: SearchCriteria;
  onSearch: (href: string) => void;
  onCancel?: () => void;
}) {
  const [dateError, setDateError] = useState(false);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const parsed = readStayForm(new FormData(event.currentTarget), initial);
    setDateError(
      parsed.kind === 'invalid' &&
        (parsed.field === 'checkInDate' || parsed.field === 'checkOutDate'),
    );
    if (parsed.kind === 'invalid') {
      const field = event.currentTarget.elements.namedItem(parsed.field);
      if (field instanceof HTMLInputElement) field.focus();
    }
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
          Check-in (optional)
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
          Check-out (optional)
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
        {initial && onCancel ? 'Update search' : 'Search stays'}
      </button>
      {onCancel && (
        <button type="button" className="rs-button" onClick={onCancel}>
          Cancel
        </button>
      )}
    </form>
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

  function chooseCity(cityCode: string) {
    const select = citySelect.current;
    if (!select) return;
    select.value = cityCode;
    select.form?.requestSubmit();
  }

  return (
    <section className="discovery-home">
      <div className="discovery-hero">
        <div className="discovery-hero__content">
          <h1>
            Find a stay in <em>Tokyo or Seoul</em>
          </h1>
          <p>Browse all stays in a city or add dates to check availability.</p>
          <StayForm
            cityRef={citySelect}
            key={href}
            initial={
              parsed.kind === 'valid'
                ? clearFilters(parsed.criteria)
                : undefined
            }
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
      <h2>Explore by city</h2>
      <div className="discovery-cities">
        {localCities.map(({ city, cityCode, country }) => {
          const photo = '/discovery/destinations/' + city.toLowerCase();
          return (
            <button
              type="button"
              key={cityCode}
              aria-label={'Browse stays in ' + city}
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

function SearchResults({
  criteria,
  navigate,
}: {
  criteria: SearchCriteria;
  navigate: PortalPageProps['navigate'];
}) {
  const [editing, setEditing] = useState(false);
  const editButton = useRef<HTMLButtonElement>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const query = searchParams(criteria).toString();

  function cancel() {
    setEditing(false);
    editButton.current?.focus();
  }
  function apply(destination: string) {
    setEditing(false);
    navigate(destination);
    heading.current?.focus();
  }
  return (
    <section className="discovery-search">
      <header className="discovery-search-header">
        <h1 ref={heading} tabIndex={-1}>
          Stays in <em>{criteria.city}</em>
        </h1>
        <p>{staySummary(criteria)}</p>
        <button
          type="button"
          ref={editButton}
          className="rs-button"
          aria-expanded={editing}
          onClick={() => setEditing(!editing)}
        >
          Edit search
        </button>
      </header>
      {editing && (
        <StayForm
          key={query}
          initial={criteria}
          onSearch={apply}
          onCancel={cancel}
        />
      )}
      <div className="discovery-search-layout">
        <SearchFilters key={query} criteria={criteria} onSearch={apply} />
        <div className="discovery-matches">
          <AppliedFilters criteria={criteria} onSearch={apply} />
          <ProviderResults key={query} criteria={criteria} />
        </div>
      </div>
    </section>
  );
}

export function DiscoverySearch({ href, navigate }: PortalPageProps) {
  const parsed = parseLocalSearchHref(href);
  if (parsed.kind === 'valid')
    return <SearchResults criteria={parsed.criteria} navigate={navigate} />;
  return (
    <section className="portal-page discovery-search">
      <h1>Search</h1>
      {parsed.kind === 'invalid' && (
        <p className="rs-status rs-status--error" role="alert">
          This search link has invalid criteria. Enter your stay details to
          search again.
        </p>
      )}
      <StayForm key={href} onSearch={navigate} />
    </section>
  );
}
