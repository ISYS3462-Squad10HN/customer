/**
 * Google sign-in needs a Google OAuth client configured in Identity, so the button stays hidden
 * until a build sets VITE_SSO_GOOGLE=true.
 */
export function googleSignInEnabled() {
  return import.meta.env.VITE_SSO_GOOGLE === 'true';
}
