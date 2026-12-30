import { StayIdeas } from './StayIdeas';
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
  sharedSearchRegions,
} from './destinations';

import { DateRange, localToday } from './DateRange';
const pastStay = 'Choose a check-in date of today or later.';

const partyFields = [
  { name: 'adults', label: 'Adults', min: 1, max: 30 },
  { name: 'children', label: 'Children', min: 0, max: 30 },
  { name: 'roomQuantity', label: 'Rooms', min: 1, max: 20 },
] as const;

function Guests({
  initial,
  onChange,
}: {
  initial?: SearchCriteria;
  onChange: () => void;
}) {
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
                onClick={() => {
                  onChange();
                  setParty({ ...party, [name]: count - 1 });
                }}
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
                onClick={() => {
                  onChange();
                  setParty({ ...party, [name]: count + 1 });
                }}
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

function StayForm({
  cityRef,
  onCityChange,
  initial,
  onSearch,
  results = false,
}: {
  cityRef?: Ref<DestinationShortcut>;
  onCityChange?: (code: string) => void;
  initial?: SearchCriteria;
  onSearch: (href: string) => void;
  results?: boolean;
}) {
  const [market, setMarket] = useState(initial?.cityCode);
  const [stayError, setStayError] = useState('');

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const parsed = readStayForm(new FormData(event.currentTarget), initial);
    if (
      parsed.kind === 'valid' &&
      parsed.criteria.checkInDate &&
      parsed.criteria.checkInDate < localToday(parsed.criteria.cityCode)
    ) {
      setStayError(pastStay);
      event.currentTarget
        .querySelector<HTMLButtonElement>('.date-launch')
        ?.focus();
      return;
    }
    if (
      parsed.kind === 'valid' &&
      (parsed.criteria.roomQuantity ?? 1) >
        (parsed.criteria.adults ?? 2) + (parsed.criteria.children ?? 0)
    ) {
      setStayError(
        'Choose at least one guest per room or reduce the number of rooms.',
      );
      event.currentTarget
        .querySelector<HTMLButtonElement>('.party-trigger')
        ?.focus();
      return;
    }
    setStayError(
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
      onChange={() => setStayError('')}
    >
      <div className="discovery-stay-form__fields">
        <DestinationPicker
          shortcut={cityRef}
          initialCode={initial?.cityCode}
          onCityChange={(code) => {
            setMarket(code);
            onCityChange?.(code);
          }}
        />
        <DateRange
          cityCode={market}
          stay={initial}
          onChange={() => setStayError('')}
        />
        <Guests initial={initial} onChange={() => setStayError('')} />
      </div>
      {stayError && (
        <p
          id="discovery-date-error"
          className="rs-status rs-status--error"
          role="alert"
        >
          {stayError}
        </p>
      )}
      <button className="rs-button rs-button--primary" type="submit">
        {results ? 'Update search' : 'Search stays'}
      </button>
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
  const roomChoice = useRef<string>('');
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
            {sharedSearchRegions ? 'Find a stay' : 'Find a stay in'}{' '}
            <em>
              {(sharedSearchRegions
                ? 'for your next trip'
                : 'Japan or South Korea'
              )
                .split(' ')
                .map((word, i) => (
                  <span key={word} className="hero-word">
                    {i ? ' ' : ''}
                    <span>{word}</span>
                  </span>
                ))}
            </em>
          </h1>
          <p>
            {sharedSearchRegions
              ? `Browse Japan and South Korea, or look up shared listings in ${sharedSearchRegions}. Choose your dates now or later.`
              : 'Browse stays now and choose your dates later.'}
          </p>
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
              if (roomChoice.current)
                destination += '&roomTypes=' + roomChoice.current;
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
      <StayIdeas
        selected={selected}
        choose={(market, type) => {
          roomChoice.current = type ?? '';
          citySelect.current?.browse(market);
          roomChoice.current = '';
        }}
      />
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
  const heading = useRef<HTMLHeadingElement>(null);
  const citySelect = useRef<DestinationShortcut>(null);
  const query = searchParams(criteria).toString();
  const scene = featuredCities.find(
    (city) => city.cityCode === criteria.cityCode,
  );

  function apply(destination: string) {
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
      </header>
      <StayForm
        key={query}
        cityRef={citySelect}
        initial={criteria}
        onSearch={apply}
        results
      />
      <div className="discovery-search-layout">
        <SearchFilters key={query} criteria={criteria} onSearch={apply} />
        <div className="discovery-matches">
          <AppliedFilters criteria={criteria} onSearch={apply} />
          <ProviderResults
            key={query}
            criteria={criteria}
            changeDestination={() => citySelect.current?.focus()}
          />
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
