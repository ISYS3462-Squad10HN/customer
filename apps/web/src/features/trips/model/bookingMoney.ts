/** Use the quoted currency's minor units; the discount is already in the total. */
export function formatBookingMoney(
  currency: string,
  amountMinor: number,
): string {
  if (
    currency.length !== 3 ||
    !/^[A-Z]{3}$/.test(currency) ||
    !Number.isSafeInteger(amountMinor) ||
    amountMinor < 0
  ) {
    throw new RangeError('Invalid booking money');
  }
  const formatter = new Intl.NumberFormat('en', {
    style: 'currency',
    currency,
    currencyDisplay: 'code',
  });
  const digits = formatter.resolvedOptions().maximumFractionDigits ?? 2;
  // Format the integer and fractional portions independently to avoid rounding large minor-unit values.
  const scale = 10n ** BigInt(digits);
  const minor = BigInt(amountMinor);
  const whole = minor / scale;
  const fraction = String(minor % scale).padStart(digits, '0');
  return formatter
    .formatToParts(whole)
    .map((part) => (part.type === 'fraction' ? fraction : part.value))
    .join('');
}
