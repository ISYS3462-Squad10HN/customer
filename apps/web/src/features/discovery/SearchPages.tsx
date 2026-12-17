import { useId, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import type { FormEvent, Ref } from 'react';
import type { PortalPageProps } from '../../app/App';
import { ProviderResults } from './ProviderResults';
import {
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
import './stayForm.css';
import {
  DestinationPicker,
  type DestinationShortcut,
} from './DestinationPicker';
import {
  featuredCities,
  countryName,
  destinationLabel,
  marketFor,
  marketTimeZone,
} from './destinations';

function localToday(cityCode?: string) {
  const timeZone = marketTimeZone(cityCode);
  return new Intl.DateTimeFormat(
    'sv-SE',
    timeZone ? { timeZone } : undefined,
  ).format(new Date());
}
const pastStay = 'Choose a check-in date of today or later.';

const partyFields = [
  { name: 'adults', label: 'Adults', min: 1, max: 30 },
  { name: 'children', label: 'Children', min: 0, max: 30 },
  { name: 'roomQuantity', label: 'Rooms', min: 1, max: 20 },
] as const;

function Guests({ initial }: { initial?: SearchCriteria }) {
  const id = useId();
  const [party, setParty] = useState({
    adults: initial?.adults ?? 2,
    children: initial?.children ?? 0,
    roomQuantity: initial?.roomQuantity ?? 1,
  });
  const guests = party.adults + party.children;
  return (
    <div className="party-field">
      <button type="button" className="party-trigger" popoverTarget={id}>
        <span>Guests &amp; rooms</span>
        <span aria-live="polite">
          {guests} {guests === 1 ? 'guest' : 'guests'} · {party.roomQuantity}{' '}
          {party.roomQuantity === 1 ? 'room' : 'rooms'}
        </span>
      </button>
      <div popover="auto" id={id} className="party-picker">
        {partyFields.map(({ name, label, min, max }) => {
          const count = party[name];
          return (
            <div key={name} className="party-stepper">
              <label htmlFor={id + name}>{label}</label>
              <button
                type="button"
                aria-label={'Decrease ' + label.toLowerCase()}
                disabled={count <= min}
                onClick={() => setParty({ ...party, [name]: count - 1 })}
              >
                −
              </button>
              <input
                id={id + name}
                name={name}
                value={count}
                readOnly
                tabIndex={-1}
              />
              <button
                type="button"
                aria-label={'Increase ' + label.toLowerCase()}
                disabled={count >= max}
                onClick={() => setParty({ ...party, [name]: count + 1 })}
              >
                +
              </button>
            </div>
          );
        })}
        <button
          type="button"
          className="rs-button rs-button--primary"
          popoverTarget={id}
          popoverTargetAction="hide"
        >
          Done
        </button>
      </div>
    </div>
  );
}

function StayDateField({
  name,
  initial,
  today,
  invalid,
  onPastDate,
}: {
  name: 'checkInDate' | 'checkOutDate';
  initial?: string;
  today: string;
  invalid: boolean;
  onPastDate: () => void;
}) {
  const id = useId();
  const [date, setDate] = useState(initial ?? '');
  return (
    <label htmlFor={id}>
      <span id={id + '-label'}>
        {name === 'checkInDate' ? 'Check-in' : 'Check-out'}
      </span>
      <span className="stay-date">
        <input
          className="rs-field"
          id={id}
          name={name}
          type="date"
          min={today}
          defaultValue={initial}
          onChange={(event) => setDate(event.currentTarget.value)}
          onInvalid={(event) => {
            if (event.currentTarget.validity.rangeUnderflow) onPastDate();
          }}
          aria-labelledby={id + '-label'}
          aria-invalid={invalid || undefined}
          aria-describedby={invalid ? 'discovery-date-error' : undefined}
        />
        <span className="rs-field stay-date__display" aria-hidden="true">
          {date ? date.split('-').reverse().join('/') : 'dd/mm/yyyy'}
        </span>
      </span>
    </label>
  );
}

function StayForm({
  cityRef,
  onCityChange,
  initial,
  onSearch,
  onCancel,
}: {
  cityRef?: Ref<DestinationShortcut>;
  onCityChange?: (code: string) => void;
  initial?: SearchCriteria;
  onSearch: (href: string) => void;
  onCancel?: () => void;
}) {
  const [dateError, setDateError] = useState('');
  const [cityCode, setCityCode] = useState(initial?.cityCode);
  const today = localToday(cityCode);
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const parsed = readStayForm(new FormData(event.currentTarget), initial);
    if (
      parsed.kind === 'valid' &&
      parsed.criteria.checkInDate &&
      parsed.criteria.checkInDate < localToday(cityCode)
    ) {
      setDateError(pastStay);
      event.currentTarget
        .querySelector<HTMLInputElement>('[name=checkInDate]')
        ?.focus();
      return;
    }
    setDateError(
      parsed.kind === 'invalid' &&
        (parsed.field === 'checkInDate' || parsed.field === 'checkOutDate')
        ? 'Choose both dates and make check-out later than check-in.'
        : '',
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
      onChange={() => setDateError('')}
    >
      <div className="discovery-stay-form__fields">
        <DestinationPicker
          shortcut={cityRef}
          initialCode={initial?.cityCode}
          onCityChange={(code) => {
            setCityCode(code);
            onCityChange?.(code);
          }}
        />
        {(['checkInDate', 'checkOutDate'] as const).map((name) => (
          <StayDateField
            key={name}
            name={name}
            initial={initial?.[name]}
            today={today}
            invalid={Boolean(dateError)}
            onPastDate={() => setDateError(pastStay)}
          />
        ))}
        <Guests initial={initial} />
      </div>
      {dateError && (
        <p
          id="discovery-date-error"
          className="rs-status rs-status--error"
          role="alert"
        >
          {dateError}
        </p>
      )}
      <button className="rs-button rs-button--primary" type="submit">
        {initial && onCancel ? 'Update search' : 'Search stays'}
      </button>
      {onCancel && (
        <button
          type="button"
          className="rs-button cancel-stay"
          onClick={onCancel}
        >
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
  const shortcutPhoto = useRef<HTMLImageElement | null>(null);
  const citySelect = useRef<DestinationShortcut>(null);

  const [selected, setSelected] = useState(
    parsed.kind === 'valid' ? parsed.criteria.cityCode : '',
  );
  const scene = selected.startsWith('KR-') ? 'seoul' : 'fuji';
  return (
    <section className="discovery-home rs-stay">
      <div className="discovery-hero">
        <div className="discovery-hero__content">
          <h1>
            Find a stay in <em>Japan or South Korea</em>
          </h1>
          <p>Browse stays now and choose your dates later.</p>
          <StayForm
            cityRef={citySelect}
            onCityChange={setSelected}
            key={href}
            initial={
              parsed.kind === 'valid'
                ? clearFilters(parsed.criteria)
                : undefined
            }
            onSearch={(destination) => {
              const showResults = () => {
                flushSync(() => openHomeSearch(destination, navigate));
                document.scrollingElement?.scrollTo({
                  top: 0,
                  behavior: 'instant',
                });
              };
              const photo = shortcutPhoto.current;
              if (
                !photo ||
                !document.startViewTransition ||
                !matchMedia(
                  '(min-width: 641px) and (prefers-reduced-motion: no-preference)',
                ).matches
              ) {
                showResults();
                return;
              }
              photo.style.viewTransitionName = 'rs-city';
              document.startViewTransition(() => {
                photo.style.viewTransitionName = '';
                showResults();
              });
            }}
          />
        </div>
        <picture key={scene} className="discovery-hero__photo">
          <source
            media="(max-width: 40rem)"
            srcSet={'/discovery/home/' + scene + '-mobile.webp'}
          />
          <img
            src={'/discovery/home/' + scene + '-1280.webp'}
            srcSet={
              '/discovery/home/' +
              scene +
              '-1280.webp 1280w, /discovery/home/' +
              scene +
              '-1920.webp 1920w'
            }
            sizes="100vw"
            width="1920"
            height="740"
            alt=""
            fetchPriority="high"
          />
        </picture>
      </div>
      <h2>Explore by city</h2>
      <div className="discovery-cities">
        {featuredCities.map((market) => {
          const { city, cityCode, country } = market;
          const photo = '/discovery/destinations/' + city.toLowerCase();
          return (
            <button
              type="button"
              key={cityCode}
              aria-label={
                'Browse stays in ' + city + ' ' + countryName(country)
              }
              onClick={(event) => {
                shortcutPhoto.current =
                  event.currentTarget.querySelector('img');
                citySelect.current?.browse(market);
                shortcutPhoto.current = null;
              }}
            >
              <img
                src={photo + '-640.webp'}
                srcSet={photo + '-360.webp 360w, ' + photo + '-640.webp 640w'}
                sizes="(max-width: 40rem) 92vw, (max-width:62rem) 45vw, 347px"
                loading="lazy"
                width="640"
                height={
                  cityCode === 'JP-TYO' || cityCode === 'KR-SEL' ? 480 : 424
                }
                alt=""
              />
              <span>
                {city} <small>{countryName(country)}</small>
              </span>
              <span className="city-arrow" aria-hidden="true" />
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
  const scene = featuredCities.find(
    (city) => city.cityCode === criteria.cityCode,
  );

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
    <section className="discovery-search rs-stay">
      <header className="discovery-search-header">
        {scene && (
          <img
            className="search-scene"
            src={
              '/discovery/destinations/' +
              scene.city.toLowerCase() +
              '-640.webp'
            }
            width="640"
            height="424"
            alt=""
          />
        )}
        <h1 ref={heading} tabIndex={-1}>
          Stays in <em>{destinationLabel(marketFor(criteria.cityCode)!)}</em>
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
  if (
    parsed.kind === 'valid' &&
    parsed.criteria.checkInDate &&
    parsed.criteria.checkInDate < localToday(parsed.criteria.cityCode)
  ) {
    return (
      <section className="discovery-search rs-stay">
        <h1>Update your stay</h1>
        <p role="alert" className="rs-status rs-status--error">
          {pastStay}
        </p>
        <StayForm key={href} initial={parsed.criteria} onSearch={navigate} />
      </section>
    );
  }
  if (parsed.kind === 'valid')
    return <SearchResults criteria={parsed.criteria} navigate={navigate} />;
  return (
    <section className="discovery-search rs-stay">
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
