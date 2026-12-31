// @vitest-environment jsdom
import { existsSync } from 'node:fs';
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { DialCodeField } from './DialCodeField';
import { focusFirstError } from './RegisterPage';
import { countries, dialCountries, dialOption } from './countries';
import { readRegistration } from './registrationRules';

let host: HTMLFormElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('form');
  document.body.append(host);
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const select = () => host.querySelector('select')!;
const flag = () => host.querySelector('.dial-code > img');

async function choose(country: string) {
  await act(async () => {
    select().selectedIndex = [...select().options].findIndex(
      (option) => option.dataset.country === country,
    );
    select().dispatchEvent(new Event('change', { bubbles: true }));
  });
}

test('shows the flag of the chosen country and submits its dial code', async () => {
  const error = vi.spyOn(console, 'error');
  await act(async () => root.render(<DialCodeField errors={{}} />));
  expect(flag()).toBeNull();
  expect(readRegistration(new FormData(host)).phone.dialCode).toBe('');

  await choose('VN');
  expect(flag()?.getAttribute('src')).toBe('/flags/vn.svg');
  expect(flag()?.getAttribute('alt')).toBe('');
  expect(select().selectedOptions[0]?.text).toBe('Vietnam (+84)');
  expect(readRegistration(new FormData(host)).phone.dialCode).toBe('+84');
  expect(error).not.toHaveBeenCalled();
});

test('tells apart countries that share a dial code, also after an error', async () => {
  await act(async () => root.render(<DialCodeField errors={{}} />));
  await choose('US');
  expect(flag()?.getAttribute('src')).toBe('/flags/us.svg');
  await choose('CA');
  expect(flag()?.getAttribute('src')).toBe('/flags/ca.svg');

  await act(async () =>
    root.render(<DialCodeField errors={{ 'phone.dialCode': 'Pick one' }} />),
  );
  expect(select().getAttribute('aria-invalid')).toBe('true');
  expect(
    document.getElementById(select().getAttribute('aria-describedby')!)
      ?.textContent,
  ).toBe('Pick one');
  expect(select().selectedOptions[0]?.text).toBe('Canada (+1)');
  expect(flag()?.getAttribute('src')).toBe('/flags/ca.svg');
});

test.each(['+247', '+383'])(
  'submits the typed code %s unchanged',
  async (code) => {
    expect(dialCountries.some(({ dialCode }) => dialCode === code)).toBe(false);
    await act(async () => root.render(<DialCodeField errors={{}} />));
    await choose('VN');
    await act(async () => {
      select().value = 'other';
      select().dispatchEvent(new Event('change', { bubbles: true }));
    });
    expect(flag()).toBeNull();
    const submitted = () => new FormData(host).getAll('phone.dialCode');
    expect(submitted()).toEqual(['']);
    const input = host.querySelector('input')!;
    expect(input.labels?.[0]?.textContent).toBe('Other country code');
    input.value = code;
    expect(submitted()).toEqual([code]);
    expect(readRegistration(new FormData(host)).phone.dialCode).toBe(code);

    // The error belongs to the text field, and the form moves focus there.
    const errors = { 'phone.dialCode': 'Fix it' };
    await act(async () => root.render(<DialCodeField errors={errors} />));
    expect(input.getAttribute('aria-invalid')).toBe('true');
    expect(select().hasAttribute('aria-invalid')).toBe(false);
    focusFirstError(host, errors);
    expect(document.activeElement).toBe(input);

    await choose('US');
    expect(host.querySelector('input')).toBeNull();
    expect(submitted()).toEqual(['+1']);
  },
);

test('a shared code from autofill selects its main country, and every choice submits the code', async () => {
  await act(async () => root.render(<DialCodeField errors={{}} />));
  const main = { '+1': 'US', '+7': 'RU', '+44': 'GB', '+212': 'MA' };
  for (const [value, country] of Object.entries(main)) {
    await act(async () => {
      select().value = value;
      select().dispatchEvent(new Event('change', { bubbles: true }));
    });
    expect(select().selectedOptions[0]?.dataset.country).toBe(country);
  }
  const values = dialCountries.map(({ optionValue }) => optionValue);
  expect(new Set(values).size).toBe(values.length);

  await choose('CA');
  expect(readRegistration(new FormData(host)).phone.dialCode).toBe('+1');
});

test.each([
  ['+84', 'VN', 'Vietnam (+84)'],
  // The residence tells apart the countries that share a code.
  ['+1', 'CA', 'Canada (+1)'],
  ['+1', 'VN', 'United States (+1)'],
])('opens with the saved code %s of a customer in %s', async (...row) => {
  const [saved, residence, option] = row;
  await act(async () =>
    root.render(
      <DialCodeField errors={{}} initial={dialOption(saved, residence)} />,
    ),
  );
  expect(select().selectedOptions[0]?.text).toBe(option);
  expect(flag()).not.toBeNull();
  expect(host.querySelector('input')).toBeNull();
  expect(readRegistration(new FormData(host)).phone.dialCode).toBe(saved);
});

test('opens with a saved code that is not in the list', async () => {
  await act(async () =>
    root.render(
      <DialCodeField errors={{}} initial={dialOption('+247', 'VN')} />,
    ),
  );
  expect(select().value).toBe('other');
  expect(flag()).toBeNull();
  expect(host.querySelector('input')?.value).toBe('+247');
  expect(new FormData(host).getAll('phone.dialCode')).toEqual(['+247']);
});

test('shows the flag of a choice the browser restored without a change event', async () => {
  // React sets the default value before the element enters the page; a restore comes after that.
  const append = host.appendChild.bind(host);
  vi.spyOn(host, 'appendChild').mockImplementation((node) => {
    const added = append(node);
    const restored = host.querySelector('select');
    if (restored) restored.value = '+84';
    return added;
  });
  await act(async () => root.render(<DialCodeField errors={{}} />));
  expect(select().selectedOptions[0]?.text).toBe('Vietnam (+84)');
  expect(flag()?.getAttribute('src')).toBe('/flags/vn.svg');
});

test('every country has a valid dial code and a flag file', () => {
  expect(dialCountries).toHaveLength(243);
  for (const { code, dialCode } of dialCountries) {
    expect(dialCode).toMatch(/^\+[1-9][0-9]{0,3}$/);
    expect(existsSync(`public/flags/${code.toLowerCase()}.svg`), code).toBe(
      true,
    );
  }
  const listed = new Set(dialCountries.map(({ code }) => code));
  expect(
    countries.map(({ code }) => code).filter((code) => !listed.has(code)),
  ).toEqual(expect.arrayContaining(['AQ', 'BV', 'GS', 'HM', 'TF', 'UM']));
});
