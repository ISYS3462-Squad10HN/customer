import {
  useEffect,
  useId,
  useRef,
  useState,
  type FormEvent,
  type InputHTMLAttributes,
} from 'react';
import { navigate, skipToContent } from '../../app/navigation';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { DialCodeField } from '../registration/DialCodeField';
import { FieldShell, describedBy } from '../registration/FieldShell';
import { countries } from '../registration/countries';
import '../registration/registration.css';
import { CheckoutError, api } from './commerceService';
import {
  canAskNewPrice,
  guestErrors,
  guestFields,
  partnerLink,
  partnerPath,
  quoteLink,
  readGuest,
  readOrder,
  replacedBy,
  toGuest,
  type GuestErrors,
  type GuestField,
  type GuestInput,
  type PmsOrder,
} from './pmsStay';
import { useCommerce, useOnline } from './session';
import { StayFields, readStay, useStayValidation } from './StayFields';

/** The PMS contract names this owner for the demo room. */
const HOTEL_SQUAD = 'SQUAD-9';
const MAX_NIGHTS = 30;

/** After these the earlier order can’t be replaced now, and perhaps never. */
const REPLACEMENT_REFUSALS = ['PREVIOUS_PAYMENT_OPEN', 'PREVIOUS_ORDER_PAID'];

/**
 * The last guest, so asking for a new price doesn't mean typing it all again. Kept in memory only:
 * personal details must not outlive the tab or reach the next customer.
 */
let remembered: { customerId: string; guest: GuestInput } | undefined;

export function PmsQuotePage({ from }: { from?: string }) {
  const { run, busy, error } = useAsyncAction();
  const [earlier, setEarlier] = useState<PmsOrder>();
  const online = useOnline();
  useEffect(() => {
    if (!from || !online) return;
    void run(async (signal) => {
      const order = await readReplaceable(from, signal);
      if (order) setEarlier(order);
    });
  }, [from, online, run]);
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Stay in <em>Hanoi</em>
      </h1>
      {from && !earlier ? (
        <>
          {busy && <p role="status">Loading your dates…</p>}
          {!online && (
            <p role="status">You’re offline. Reconnect to get a new price.</p>
          )}
          {error && (
            <p role="alert">
              {error} <a href={partnerLink('all')}>Check Partner stays</a>
            </p>
          )}
        </>
      ) : (
        <div className="purchase-layout partner-quote">
          <HotelOverview />
          <QuoteForm earlier={earlier} />
        </div>
      )}
    </section>
  );
}

/**
 * Reads the order a new price would replace. One that may be paid, booked or replaced already must
 * not get a second price beside it, so the customer goes to its own page instead.
 */
async function readReplaceable(id: string, signal: AbortSignal) {
  const order = readOrder(
    await api<PmsOrder>(partnerPath + '/' + id, signal),
    id,
  );
  if (canAskNewPrice(order)) return order;
  navigate(partnerLink(id), true);
  return undefined;
}

function HotelOverview() {
  return (
    <div className="stay-overview">
      <img
        src="/src/features/discovery/fixtures/double.webp"
        alt="Sample double room"
      />
      <div>
        <h2>Hanoi Lotus Hotel</h2>
        <p>Lotus Double · Free Wi-Fi · 2 guests per room</p>
        <p>
          The hotel sets the price and takes the payment on its own page. Asking
          for a price books nothing.
        </p>
        <a className="partner-link" href={partnerLink('all')}>
          View partner stays in Trips
        </a>
      </div>
    </div>
  );
}

function QuoteForm({ earlier }: { earlier?: PmsOrder }) {
  const { customerId } = useCommerce()!;
  const online = useOnline();
  const { run, busy, error } = useAsyncAction();
  const form = useRef<HTMLFormElement>(null);
  const [errors, setErrors] = useState<GuestErrors>({});
  const stay = useStayValidation(MAX_NIGHTS);
  const [isRefused, setIsRefused] = useState(false);
  // A request whose reply was lost must reach Commerce as the same request. It is not checked
  // again first, so a payment page opened in between is left to the hotel, which refunds it.
  const attempt = useRef<{ typed: string; key: string; request: object }>(
    undefined,
  );
  const known =
    remembered?.customerId === customerId ? remembered.guest : undefined;

  const readForm = () => readGuest(new FormData(form.current!));
  const recheck = (name: GuestField) =>
    setErrors((shown) => ({ ...shown, [name]: guestErrors(readForm())[name] }));

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy || !online) return;
    const data = new FormData(event.currentTarget);
    const guest = readGuest(data);
    const found = guestErrors(guest);
    setErrors(found);
    if (!stay.validate(event.currentTarget, data)) return;
    const first = guestFields.find((name) => found[name]);
    if (first) return focusField(event.currentTarget, first);
    void run(async (signal) => {
      const details = {
        stay: readStay(data),
        squadCode: HOTEL_SQUAD,
        guest: toGuest(guest),
      };
      const typed = JSON.stringify(details);
      if (attempt.current?.typed !== typed) {
        // The form may have been open for a while, and the earlier price paid in another tab.
        const latest =
          earlier && (await readReplaceable(earlier.orderId, signal));
        if (earlier && !latest) return;
        attempt.current = {
          typed,
          key: crypto.randomUUID(),
          request: {
            ...details,
            replacesOrderId: latest && replacedBy(latest),
          },
        };
      }
      remembered = { customerId, guest };
      const answer = await api<PmsOrder>(
        partnerPath,
        signal,
        attempt.current.request,
        attempt.current.key,
      ).catch((cause: unknown) => {
        // Commerce refused it, so the next try starts from the earlier order's current state.
        if (cause instanceof CheckoutError && cause.status === 409) {
          attempt.current = undefined;
          setIsRefused(REPLACEMENT_REFUSALS.includes(cause.code));
        }
        throw cause;
      });
      // Back must not return to a filled form that would ask for the same stay again.
      navigate(partnerLink(readOrder(answer, answer.orderId).orderId), true);
    });
  }

  const field = { errors, known };
  // Not busy: the offline message inside must be read while a request runs.
  return (
    <form
      ref={form}
      className="purchase-summary registration"
      noValidate
      onSubmit={submit}
      onBlur={({ target }) => {
        if (isGuestField(target) && target.value) recheck(target.name);
      }}
      onChange={(event) => {
        stay.recheck(event);
        const { target } = event;
        if (isGuestField(target) && errors[target.name]) recheck(target.name);
      }}
    >
      <h2>{earlier ? 'Get a new price' : 'Get the hotel’s price'}</h2>
      <fieldset className="partner-group">
        <legend>Your stay</legend>
        <StayFields initial={earlier?.stay} errors={stay.errors} />
      </fieldset>
      <fieldset className="partner-group">
        <legend>Main guest</legend>
        <p className="registration__hint">
          The hotel needs these details to book the room.
        </p>
        <GuestText
          {...field}
          name="fullName"
          label="Full name"
          autoComplete="name"
        />
        <GuestText
          {...field}
          name="email"
          label="Email"
          type="email"
          autoComplete="email"
        />
        <div className="registration__phone">
          <DialCodeField errors={errors} initial={known?.['phone.dialCode']} />
          <GuestText
            {...field}
            name="phone.number"
            label="Phone number"
            hint="Leave out a first 0 that you only dial within the country."
            type="tel"
            autoComplete="tel-national"
          />
        </div>
        <GuestCountry {...field} />
      </fieldset>
      {error && <p role="alert">{error}</p>}
      {earlier && isRefused && (
        <a
          className="partner-link"
          href={quoteLink()}
          onClick={(event) => {
            // The path stays the same, so the portal wouldn't move the focus itself.
            skipToContent(event);
            if (event.defaultPrevented) navigate(quoteLink());
          }}
        >
          Start a new request
        </a>
      )}
      {!online && <p role="status">You’re offline. Reconnect to continue.</p>}
      <button
        type="submit"
        className="rs-button rs-button--primary"
        aria-disabled={busy || !online}
      >
        {busy ? 'Sending your request…' : 'Get price'}
      </button>
    </form>
  );
}

function isGuestField(
  target: EventTarget,
): target is HTMLInputElement & { name: GuestField } {
  return guestFields.some((name) => name === (target as HTMLInputElement).name);
}

function focusField(form: HTMLFormElement, name: GuestField) {
  (form.elements.namedItem(name) as HTMLElement).focus();
}

type FieldProps = { errors: GuestErrors; known?: GuestInput };

function GuestText({
  name,
  label,
  hint,
  errors,
  known,
  ...input
}: FieldProps & {
  name: GuestField;
  label: string;
  hint?: string;
} & InputHTMLAttributes<HTMLInputElement>) {
  const id = useId();
  const error = errors[name];
  return (
    <FieldShell id={id} label={label} hint={hint} error={error}>
      <input
        {...input}
        className="rs-field"
        id={id}
        name={name}
        required
        defaultValue={known?.[name]}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy(id, hint, error)}
      />
    </FieldShell>
  );
}

function GuestCountry({ errors, known }: FieldProps) {
  const id = useId();
  const error = errors.countryCode;
  return (
    <FieldShell id={id} label="Country" error={error}>
      <select
        className="rs-field"
        id={id}
        name="countryCode"
        autoComplete="country"
        required
        defaultValue={known?.countryCode ?? ''}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy(id, undefined, error)}
      >
        <option value="" disabled>
          Select a country
        </option>
        {countries.map(({ code, name }) => (
          <option key={code} value={code}>
            {name}
          </option>
        ))}
      </select>
    </FieldShell>
  );
}
