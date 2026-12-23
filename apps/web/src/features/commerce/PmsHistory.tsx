import { useCallback, useEffect, useState } from 'react';
import { useAsyncAction } from '../../shared/headless/useAsyncAction';
import { formatBookingMoney } from '../trips/model/bookingMoney';
import { api } from './commerceService';
import {
  cancellationText,
  partnerLink,
  partnerPath,
  paymentText,
  quoteLink,
  readOrder,
  title,
  type PmsOrder,
} from './pmsStay';
import { useOnline } from './session';

type Stays = { orders: PmsOrder[]; unreadable: number };

/** Keeps the stays that can be shown, so one damaged stay doesn't hide a confirmed one. */
function readStays(data: PmsOrder[]): Stays {
  const orders = data.flatMap((order) => {
    try {
      return [readOrder(order, order?.orderId)];
    } catch {
      return [];
    }
  });
  return { orders, unreadable: data.length - orders.length };
}

export function PmsHistory() {
  const { run, busy, error } = useAsyncAction();
  const online = useOnline();
  const [stays, setStays] = useState<Stays>();
  const load = useCallback(
    () =>
      void run(async (signal) => {
        const data = await api<PmsOrder[]>(partnerPath, signal);
        if (!Array.isArray(data))
          throw new Error(
            'Couldn’t load your partner stays. Refresh to try again.',
          );
        setStays(readStays(data));
      }),
    [run],
  );
  useEffect(() => {
    if (!online) return;
    load();
    // The Back button can restore this page from memory without loading it again.
    window.addEventListener('pageshow', load);
    return () => window.removeEventListener('pageshow', load);
  }, [load, online]);
  const isEmpty = stays?.orders.length === 0 && stays.unreadable === 0;
  return (
    <section className="rs-stay purchase-page">
      <h1>
        Partner <em>stays</em>
      </h1>
      <div className="purchase-actions">
        <a className="partner-link" href="/trips">
          My trips
        </a>
        <a className="partner-link" href={quoteLink()}>
          New Hanoi stay
        </a>
        <button
          type="button"
          className="rs-button"
          aria-disabled={busy || !online}
          onClick={() => online && load()}
        >
          Refresh stays
        </button>
      </div>
      {!online && (
        <p role="status">
          You’re offline. Partner stays will refresh when you reconnect.
        </p>
      )}
      {busy && <p role="status">Loading stays…</p>}
      {error && <p role="alert">{error}</p>}
      {isEmpty && !error && !busy && online && (
        <p role="status">
          No partner stays yet.{' '}
          <a href={quoteLink()}>Get a hotel’s price in Hanoi</a>
        </p>
      )}
      {stays?.orders.map((order) => (
        <StayRow key={order.orderId} order={order} />
      ))}
      {stays && stays.unreadable > 0 && (
        <p role="status">
          {stays.unreadable} {stays.unreadable === 1 ? 'stay' : 'stays'}{' '}
          couldn’t be shown. Refresh to try again.
        </p>
      )}
    </section>
  );
}

function StayRow({ order }: { order: PmsOrder }) {
  const price =
    order.amountMinor !== null && order.currency
      ? ' · ' + formatBookingMoney(order.currency, order.amountMinor)
      : '';
  const money = paymentText(order);
  return (
    <a className="partner-row" href={partnerLink(order.orderId)}>
      <strong>Hanoi Lotus Hotel{price}</strong>
      <span>
        {order.stay.checkInDate} to {order.stay.checkOutDate}
      </span>
      <span>
        {title(order)}
        {order.cancellation === 'REQUESTED' && cancellationText(order)
          ? ' · Cancellation requested'
          : ''}
        {money ? ' · ' + money : ''}
      </span>
    </a>
  );
}
