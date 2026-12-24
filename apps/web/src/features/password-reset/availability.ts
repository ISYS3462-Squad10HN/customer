/**
 * Password reset stays hidden until Identity (#279), gateway forwarding and reset mail
 * are verified together. Set VITE_PASSWORD_RESET=true at build time to expose the link
 * and both pages; otherwise the routes show the portal's "unavailable" page.
 */
export function passwordResetEnabled() {
  return import.meta.env.VITE_PASSWORD_RESET === 'true';
}
