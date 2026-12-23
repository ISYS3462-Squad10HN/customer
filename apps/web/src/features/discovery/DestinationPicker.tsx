import { useId, useImperativeHandle, useRef, useState } from 'react';
import { flushSync } from 'react-dom';
import type { Ref } from 'react';
import {
  countryChoices,
  searchableCities,
  countryName,
  destinationLabel,
  marketFor,
  resolveName,
  suggestions,
} from './destinations';
import type { Destination } from './destinations';
import './destinationPicker.css';

export type DestinationShortcut = {
  browse: (market: Destination) => void;
  focus: () => void;
};

export function DestinationPicker({
  initialCode,
  shortcut,
  onCityChange,
}: {
  initialCode?: string;
  shortcut?: Ref<DestinationShortcut>;
  onCityChange?: (code: string) => void;
}) {
  const listId = useId();
  const input = useRef<HTMLInputElement>(null);
  const initial = marketFor(initialCode ?? '');
  const [selected, setSelected] = useState(initial);
  const [value, setValue] = useState(initial ? destinationLabel(initial) : '');
  const [open, setOpen] = useState(false);
  const [above, setAbove] = useState(false);
  const [active, setActive] = useState(-1);
  const [limit, setLimit] = useState(25);
  const [country, setCountry] = useState('');
  const [region, setRegion] = useState('');
  const browsing = !!selected || !value;
  const inCountry =
    open && country && browsing
      ? searchableCities.filter((m) => m.country === country)
      : [];
  const regions = [...new Set(inCountry.map((m) => m.region))].sort();
  const results = !open
    ? []
    : inCountry.length
      ? inCountry.filter((m) => !region || m.region === region)
      : suggestions(selected ? '' : value);
  function narrow(code: string, area = '') {
    setCountry(code);
    setRegion(area);
    setLimit(25);
    setActive(-1);
    input.current?.focus({ preventScroll: true });
  }
  function openList() {
    const bounds = input.current?.getBoundingClientRect();
    if (bounds) {
      const below = window.innerHeight - bounds.bottom;
      setAbove(below < 390 && bounds.top > below && bounds.top > 350);
    }
    setOpen(true);
  }

  function choose(market: Destination) {
    setSelected(market);
    setValue(destinationLabel(market));
    setOpen(false);
    setActive(-1);
    onCityChange?.(market.cityCode);
    input.current?.setCustomValidity('');
  }
  useImperativeHandle(shortcut, () => ({
    focus: () => input.current?.focus(),
    browse(market) {
      // Commit the selected code before native validation reads the form.
      flushSync(() => choose(market));
      input.current?.form?.requestSubmit();
    },
  }));

  function move(index: number) {
    setActive(index);
    if (index >= limit) setLimit(index + 25);
    requestAnimationFrame(() =>
      document
        .getElementById(listId + '-' + index)
        ?.scrollIntoView?.({ block: 'nearest' }),
    );
  }

  return (
    <div
      className="destination-field"
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) {
          setOpen(false);
          setActive(-1);
        }
      }}
      onKeyDown={(event) => {
        if (event.key === 'Escape') {
          input.current?.focus({ preventScroll: true });
          setOpen(false);
          setActive(-1);
        }
      }}
    >
      <label htmlFor={listId + '-input'}>Destination</label>
      <input
        ref={input}
        id={listId + '-input'}
        className="rs-field"
        role="combobox"
        autoComplete="off"
        aria-autocomplete="list"
        aria-expanded={open}
        aria-controls={listId}
        aria-activedescendant={
          open && active >= 0 ? listId + '-' + active : undefined
        }
        placeholder="City or region"
        value={value}
        required
        onFocus={(event) => {
          event.target.select();
          openList();
        }}
        onClick={openList}
        onChange={(event) => {
          const text = event.target.value;
          setCountry('');
          setRegion('');
          setValue(text);
          setSelected(undefined);
          setOpen(true);
          setActive(-1);
          setLimit(25);
          const exact = resolveName(text);
          event.target.setCustomValidity(
            text && !exact ? 'Select a destination from the list.' : '',
          );
          onCityChange?.(exact?.cityCode ?? '');
        }}
        onKeyDown={(event) => {
          if (event.nativeEvent.isComposing) return;
          if (event.key === 'Escape') {
            setOpen(false);
            setActive(-1);
            return;
          }
          if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
            event.preventDefault();
            const count = open
              ? results.length
              : suggestions(selected ? '' : value).length;
            setOpen(true);
            if (count)
              move(
                event.key === 'ArrowDown'
                  ? Math.min(active + 1, count - 1)
                  : Math.max(0, active - 1),
              );
          }
          if (event.key === 'Enter' && open) {
            const choice =
              results[active] ??
              (results.length === 1 ? results[0] : undefined);
            if (choice) {
              event.preventDefault();
              choose(choice);
            }
          }
        }}
      />
      <input
        type="hidden"
        name="cityCode"
        value={selected?.cityCode ?? resolveName(value)?.cityCode ?? ''}
      />
      <div hidden={!open} className="destination-menu" data-above={above}>
        {browsing && (
          <div className="place-tools">
            <div>
              {['', ...countryChoices].map((c) => (
                <button
                  type="button"
                  key={c}
                  aria-pressed={country === c}
                  onClick={() => narrow(c)}
                >
                  {c ? countryName(c) : 'Popular'}
                </button>
              ))}
            </div>
            {regions.length > 1 && (
              <select
                aria-label="Region"
                value={region}
                onChange={(e) => narrow(country, e.target.value)}
              >
                <option value="">All regions</option>
                {regions.map((r) => (
                  <option key={r}>{r}</option>
                ))}
              </select>
            )}
          </div>
        )}
        <p role="status">
          {browsing && !country
            ? 'Popular destinations'
            : results.length
              ? results.length + ' matches'
              : 'No matches. Try another city or region.'}
        </p>
        <ul
          role="listbox"
          aria-label="Destinations"
          id={listId}
          key={value + country + region}
          onScroll={(event) => {
            const list = event.currentTarget;
            if (
              list.scrollHeight - list.scrollTop - list.clientHeight < 80 &&
              limit < results.length
            )
              setLimit(limit + 25);
          }}
        >
          {results.slice(0, limit).map((market, index) => (
            <li
              key={market.cityCode}
              id={listId + '-' + index}
              role="option"
              aria-selected={selected?.cityCode === market.cityCode}
              className={index === active ? 'highlighted' : undefined}
              onMouseDown={(event) => event.preventDefault()}
              onClick={() => {
                input.current?.focus({ preventScroll: true });
                choose(market);
              }}
            >
              <strong>{market.city}</strong>
              <span>
                {market.region === market.city ? '' : market.region + ', '}
                {countryName(market.country)} · {market.native}
              </span>
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}
