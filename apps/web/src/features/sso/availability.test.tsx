import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, expect, test, vi } from 'vitest';
import { AuthRoute } from '../../app/AuthRoute';
import { RegisterPage } from '../registration/RegisterPage';
import { SignInPage } from '../sign-in/SignInPage';
import { googleSignInEnabled } from './availability';

afterEach(() => vi.unstubAllEnvs());

test('Google stays hidden until the build enables it', () => {
  vi.stubEnv('VITE_SSO_GOOGLE', '');
  expect(googleSignInEnabled()).toBe(false);
  expect(renderToStaticMarkup(<SignInPage />)).not.toContain('Google');
  expect(renderToStaticMarkup(<RegisterPage />)).not.toContain('Google');
});

test('an enabled build offers Google on sign-in and registration', () => {
  vi.stubEnv('VITE_SSO_GOOGLE', 'true');
  const signIn = renderToStaticMarkup(
    <SignInPage href="/sign-in?returnTo=%2Ftrips" />,
  );
  expect(signIn).toContain('Continue with Google');
  expect(signIn).toContain(
    'href="/api/auth/sso/google/authorization?returnTo=%2Ftrips"',
  );
  expect(renderToStaticMarkup(<RegisterPage />)).toContain(
    'Sign up with Google',
  );
});

test('the shared account card keeps the Google button and its return path', () => {
  const card = (href: string) =>
    renderToStaticMarkup(<AuthRoute href={href} navigate={vi.fn()} />);
  vi.stubEnv('VITE_SSO_GOOGLE', '');
  expect(card('/sign-in')).not.toContain('Google');
  expect(card('/register')).not.toContain('Google');

  vi.stubEnv('VITE_SSO_GOOGLE', 'true');
  expect(card('/sign-in?returnTo=%2Ftrips')).toContain(
    'href="/api/auth/sso/google/authorization?returnTo=%2Ftrips"',
  );
  expect(card('/register')).toContain('Sign up with Google');
});
