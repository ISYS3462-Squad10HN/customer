import { useId, useState } from 'react';
import { FieldShell, describedBy } from './FieldShell';
import { dialCountries } from './countries';
import type { FieldErrors } from './registrationRules';

/**
 * A native select with the chosen country's flag beside it. Flags are decorative: the option text
 * names the country. Browsers with customizable selects also show a flag in each option; the others
 * show the same list as text.
 */
export function DialCodeField({ errors }: { errors: FieldErrors }) {
  const id = useId();
  // Countries can share a code, such as +1, so the flag follows the option and not the value.
  const [country, setCountry] = useState<string>();
  const error = errors['phone.dialCode'];
  return (
    <FieldShell id={id} label="Country code" error={error}>
      <div className="dial-code" data-selected={country ? true : undefined}>
        {country && <Flag code={country} />}
        <select
          className="rs-field"
          id={id}
          name="phone.dialCode"
          autoComplete="tel-country-code"
          defaultValue=""
          required
          aria-invalid={error ? true : undefined}
          aria-describedby={describedBy(id, undefined, error)}
          onChange={(event) =>
            setCountry(event.target.selectedOptions[0]?.dataset.country)
          }
        >
          <option value="" disabled>
            Select a country code
          </option>
          {dialCountries.map(({ code, name, dialCode }) => (
            <option key={code} value={dialCode} data-country={code}>
              <Flag code={code} />
              {`${name} (${dialCode})`}
            </option>
          ))}
        </select>
      </div>
    </FieldShell>
  );
}

function Flag({ code }: { code: string }) {
  return (
    <img
      className="dial-code__flag"
      src={`/flags/${code.toLowerCase()}.svg`}
      alt=""
      width={24}
      height={18}
      loading="lazy"
    />
  );
}
