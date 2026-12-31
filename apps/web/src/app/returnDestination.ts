import { authSwitchHref, readPortalUrl } from './routes';

/**
 * Where the customer was going before we sent an email (#18, #19). The link in that email usually
 * opens in a new tab, which knows nothing about the page that asked for the sign-in.
 */
const key = 'roomscanner:return';
/** As long as a password reset link works. */
const lifetime = 60 * 60 * 1000;

/**
 * Selections that a protected page may carry. An address with anything else, such as a payment
 * reference or a token, is not saved at all.
 */
const savedKeys = new Set([
  'adults',
  'amenities',
  'branchId',
  'categories',
  'checkInDate',
  'checkOutDate',
  'children',
  'city',
  'cityCode',
  'country',
  'matchMode',
  'providerId',
  'q',
  'roomId',
  'roomQuantity',
  'roomTypes',
  'source',
]);

/** Saves the destination of an account page address, or forgets the last one if it has none. */
export function rememberDestination(accountHref: string, now = Date.now()) {
  forgetDestination();
  const target = readPortalUrl(
    readPortalUrl(authSwitchHref('/sign-in', accountHref))?.searchParams.get(
      'returnTo',
    ) ?? null,
  );
  if (!target || [...target.searchParams.keys()].some((k) => !savedKeys.has(k)))
    return;
  try {
    window.localStorage.setItem(
      key,
      JSON.stringify({
        href: target.pathname + target.search,
        until: now + lifetime,
      }),
    );
  } catch {
    // Storage may be blocked; the customer then lands on Account.
  }
}

/** The sign-in address that leads back to the saved destination, checked again. */
export function rememberedSignIn(now = Date.now()) {
  try {
    const { href, until } = JSON.parse(
      window.localStorage.getItem(key) ?? '{}',
    ) as Record<string, unknown>;
    if (
      typeof href === 'string' &&
      typeof until === 'number' &&
      until > now &&
      until <= now + lifetime
    )
      return authSwitchHref(
        '/sign-in',
        '/sign-in?' + new URLSearchParams({ returnTo: href }),
      );
    forgetDestination();
  } catch {
    // Blocked storage or a damaged value.
  }
  return '/sign-in';
}

export function forgetDestination() {
  try {
    window.localStorage.removeItem(key);
  } catch {
    // Nothing was saved either.
  }
}
