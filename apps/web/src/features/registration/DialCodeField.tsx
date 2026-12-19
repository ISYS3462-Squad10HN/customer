import { useId, useState } from 'react';
import { FieldShell, describedBy } from './FieldShell';
import { dialCountries } from './countries';
import type { FieldErrors } from './registrationRules';

/** Option that opens the text field. It is never submitted. */
const other = 'other';

/**
 * A native select with the chosen country's flag beside it. Flags are decorative: the option text
 * names the country. Browsers with customizable selects also show a flag in each option; the others
 * show the same list as text. "Other" opens a text field, so a code outside the list, such as +247,
 * can still be entered.
 */
export function DialCodeField({ errors }: { errors: FieldErrors }) {
  const id = useId();
  // Countries can share a code, such as +1, so the flag follows the option and not the value.
  const [country, setCountry] = useState<string>();
  const [manual, setManual] = useState(false);
  const error = errors['phone.dialCode'];
  const listError = manual ? undefined : error;
  const list = (
    <FieldShell id={id} label="Country code" error={listError}>
      <div className="dial-code" data-selected={country ? true : undefined}>
        {country && <Flag code={country} />}
        <select
          className="rs-field"
          id={id}
          // Only one of the two controls submits the code and receives focus on an error.
          name={manual ? undefined : 'phone.dialCode'}
          autoComplete="tel-country-code"
          defaultValue=""
          required
          aria-invalid={listError ? true : undefined}
          aria-describedby={describedBy(id, undefined, listError)}
          onChange={(event) => {
            setCountry(event.target.selectedOptions[0]?.dataset.country);
            setManual(event.target.value === other);
          }}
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
          <option value={other}>Other country code</option>
        </select>
      </div>
    </FieldShell>
  );
  return (
    <>
      {list}
      {manual && <ManualDialCode error={error} />}
    </>
  );
}

function ManualDialCode({ error }: { error?: string }) {
  const id = useId();
  const hint = 'Start with +, for example +247.';
  return (
    <FieldShell id={id} label="Other country code" hint={hint} error={error}>
      <input
        className="rs-field"
        id={id}
        name="phone.dialCode"
        type="tel"
        autoComplete="tel-country-code"
        required
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy(id, hint, error)}
      />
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
