import { RegisterPage } from '../features/registration/RegisterPage';
import { SignInPage } from '../features/sign-in/SignInPage';
import { AuthLayout } from '../shared/ui/AuthLayout';
import type { PortalPageProps } from './App';
import { authSwitchHref, readPortalUrl } from './routes';

/**
 * Serves both /sign-in and /register. The shell renders the same component for either
 * address, so the card stays mounted and animates between the two forms.
 */
export function AuthRoute({ href }: PortalPageProps) {
  const path = readPortalUrl(href)?.pathname.replace(/\/$/, '');
  return (
    <AuthLayout
      side={path === '/register' ? 'register' : 'signIn'}
      forms={{
        signIn: <SignInPage href={href} />,
        register: (
          <RegisterPage signInHref={authSwitchHref('/sign-in', href)} />
        ),
      }}
    />
  );
}
