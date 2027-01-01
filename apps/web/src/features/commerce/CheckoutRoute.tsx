import type { PortalPageProps } from '../../app/App';
import { useLogin } from '../../app/CustomerPortal';
import { signInHref } from '../../app/routes';
import { CheckoutPage, PaymentRecovery } from './CheckoutPage';
import { isId } from './commerceService';
import './commerce.css';

export function CheckoutRoute({
  href,
  demo = false,
}: PortalPageProps & { demo?: boolean }) {
  const login = useLogin();
  if (!login?.customerId) {
    return (
      <section className="rs-stay purchase-page">
        <h1>Checkout</h1>
        <p>Sign in to continue.</p>
        <a className="rs-button rs-button--primary" href={signInHref(href)}>
          Sign in
        </a>
      </section>
    );
  }
  const search = new URL(href, location.origin).searchParams;
  const id = search.get('reconcile');
  if (isId(id) && search.size === 1)
    return (
      <PaymentRecovery
        key={id}
        bookingId={id}
        service={login.bookings}
        demo={demo}
      />
    );
  return (
    <CheckoutPage
      key={href}
      href={href}
      customer={login.customerId}
      demo={demo}
    />
  );
}
