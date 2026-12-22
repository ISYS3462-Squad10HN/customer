// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { App } from '../../../app/App';
import type { PortalPageProps, PortalPages } from '../../../app/App';
import { navigate } from '../../../app/navigation';
import { TripsProvider, useTripsMemory } from './TripsProvider';
import { TripsListRoute, TripsOrderRoute } from './TripsRoutes';
import { fixtureService } from '../../../../examples/trips/fixtures';
import type { BookingService } from '../services/bookingService';
import {
  BookingReadError,
  createBookingService,
} from '../services/bookingService';

const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
let service: BookingService;
let sessionKey: string;
const kyoto = '019af234-5100-7000-8d00-000000000003';
function List(props: PortalPageProps) {
  return (
    <TripsListRoute {...props} service={service} sessionKey={sessionKey} />
  );
}
function Order(props: PortalPageProps) {
  return (
    <TripsOrderRoute {...props} service={service} sessionKey={sessionKey} />
  );
}
const pages: PortalPages = { trips: List, order: Order };
async function render() {
  await act(async () =>
    root.render(
      <StrictMode>
        <TripsProvider service={service} sessionKey={sessionKey}>
          <App
            pages={pages}
            session={{ status: 'signed-in', admin: false, premium: false }}
          />
        </TripsProvider>
      </StrictMode>,
    ),
  );
}
async function click(text: string) {
  const button = [...host.querySelectorAll('button, a')].find(
    (node) => node.textContent === text,
  )!;
  expect(button).toBeDefined();
  await act(async () => (button as HTMLElement).click());
}
async function openKyoto() {
  await click('Load more');
  await act(async () =>
    host
      .querySelector<HTMLButtonElement>(`[data-trip-open="${kyoto}"]`)!
      .click(),
  );
}
beforeEach(() => {
  document.body.append(host);
  root = createRoot(host);
  sessionKey = 'login-a';
  service = fixtureService('normal');
  vi.spyOn(service, 'list');
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  window.history.replaceState(null, '', '/trips');
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

test('later-page close and repeated history returns preserve rows, cursors and opener focus in the real shell', async () => {
  await render();
  const initialCalls = vi.mocked(service.list).mock.calls.length;
  await openKyoto();
  expect(location.pathname).toBe('/trips/' + kyoto);
  await click('Close details');
  expect(host.textContent).toContain('Kyoto Riverside Inn');
  expect(document.activeElement?.getAttribute('data-trip-open')).toBe(kyoto);
  expect(service.list).toHaveBeenCalledTimes(initialCalls + 1);
  // Strict Mode performs an extra initial read; compare subsequent navigation only.
  const calls = vi.mocked(service.list).mock.calls.length;
  await act(async () => navigate('/trips/' + kyoto));
  await act(async () => navigate('/trips'));
  expect(document.activeElement?.getAttribute('data-trip-open')).toBe(kyoto);
  expect(service.list).toHaveBeenCalledTimes(calls);
  await click('Refresh bookings');
  expect(host.querySelector(`[data-trip-open="${kyoto}"]`)).toBeNull();
  expect(vi.mocked(service.list).mock.calls.at(-1)?.[0].cursor).toBeNull();
});

test('the selected server group survives order navigation and session replacement starts over', async () => {
  await render();
  await click('Past');
  const opener = host.querySelector<HTMLButtonElement>(
    '.trips-list [data-trip-open]',
  )!;
  await act(async () => opener.click());
  await click('Back to Trips');
  expect(host.querySelector('[aria-pressed=true]')?.textContent).toBe('Past');
  expect(document.activeElement?.getAttribute('data-trip-open')).toBe(
    opener.dataset.tripOpen,
  );
  sessionKey = 'login-b';
  await render();
  expect(host.querySelector('[aria-pressed=true]')?.textContent).toBe(
    'Pending and Active',
  );
  expect(host.textContent).not.toContain('Tokyo Garden Hotel');
  expect(vi.mocked(service.list).mock.calls.at(-1)?.[0].cursor).toBeNull();
});

test('partial results stay visible and a stale refresh cannot reach another login', async () => {
  const fixture = service;
  const first = await fixture.list({
    group: 'PENDING_AND_ACTIVE',
    cursor: null,
    limit: 20,
    signal: new AbortController().signal,
  });
  let finishOldRefresh!: (response: Response) => void;
  const oldRefresh = new Promise<Response>((resolve) => {
    finishOldRefresh = resolve;
  });
  let holdNextRead = false;
  service = createBookingService(async () => {
    if (sessionKey === 'login-b')
      return Response.json({ items: [], nextCursor: null });
    if (holdNextRead) return oldRefresh;
    return Response.json({ items: [null, ...first.items], nextCursor: null });
  });
  await render();
  const notice = 'Some bookings could not be shown.';
  expect(host.querySelector('[aria-atomic="true"]')?.textContent).toContain(
    notice,
  );
  expect(host.querySelectorAll('[data-trip-open]')).toHaveLength(
    first.items.length,
  );
  expect(host.textContent).not.toContain('No bookings in this group.');

  holdNextRead = true;
  await click('Refresh bookings');
  sessionKey = 'login-b';
  await render();
  await act(async () =>
    finishOldRefresh(
      Response.json({ items: [null, ...first.items], nextCursor: null }),
    ),
  );
  expect(host.querySelector('[data-trip-open]')).toBeNull();
  expect(host.textContent).not.toContain(notice);
  expect(host.textContent).toContain('No bookings in this group.');
});

test('an authorization refusal on detail removes retained pages and prevents restoring private rows', async () => {
  await render();
  vi.spyOn(service, 'detail').mockRejectedValue(
    new BookingReadError('unauthorized'),
  );
  await openKyoto();
  expect(host.textContent).toContain('Your session is no longer available');
  await click('Back to Trips');
  expect(host.querySelector('[data-trip-open]')).toBeNull();
  expect(host.textContent).not.toContain('Kyoto Riverside Inn');
  expect(host.textContent).toContain('Your session is no longer available');
});

test('an absent provider or mismatched service/session cannot expose another login memory', async () => {
  function Probe() {
    const memory = useTripsMemory(service, sessionKey);
    return <p>{memory ? 'bound' : 'unbound'}</p>;
  }
  await act(async () => root.render(<Probe />));
  expect(host.textContent).toBe('unbound');
  await act(async () =>
    root.render(
      <TripsProvider service={fixtureService('empty')} sessionKey={sessionKey}>
        <Probe />
      </TripsProvider>,
    ),
  );
  expect(host.textContent).toBe('unbound');
  await act(async () =>
    root.render(
      <TripsProvider service={service} sessionKey="different">
        <Probe />
      </TripsProvider>,
    ),
  );
  expect(host.textContent).toBe('unbound');
  await act(async () =>
    root.render(
      <TripsProvider service={service} sessionKey={sessionKey}>
        <Probe />
      </TripsProvider>,
    ),
  );
  expect(host.textContent).toBe('bound');
});

test('shared footer navigation preserves Trips restoration and current-page focus behavior', async () => {
  await render();
  const main = host.querySelector('main')!;
  main.scrollIntoView = vi.fn();
  await openKyoto();
  const footer = host.querySelector('footer')!;
  await act(async () =>
    footer.querySelector<HTMLAnchorElement>('a[href="/trips"]')!.click(),
  );
  expect(location.pathname).toBe('/trips');
  expect(document.activeElement?.getAttribute('data-trip-open')).toBe(kyoto);
  expect(host.textContent).toContain('Kyoto Riverside Inn');
  const reads = vi.mocked(service.list).mock.calls.length;
  await act(async () =>
    footer.querySelector<HTMLAnchorElement>('a[href="/trips"]')!.click(),
  );
  expect(document.activeElement).toBe(main);
  expect(main.scrollIntoView).toHaveBeenCalledWith({ block: 'start' });
  expect(service.list).toHaveBeenCalledTimes(reads);
  expect(host.querySelectorAll('main')).toHaveLength(1);
  expect(host.querySelectorAll('footer')).toHaveLength(1);
  expect(
    host.querySelectorAll('a[aria-label="RoomScanner home"] img'),
  ).toHaveLength(2);
});

test('clearing a Search URL from the footer still focuses main after the Trips round trip', async () => {
  await render();
  const main = host.querySelector('main')!;
  main.scrollIntoView = vi.fn();
  await openKyoto();
  await click('Close details');
  await act(async () => navigate('/search?cityCode=JP-TYO'));
  const search = host.querySelector<HTMLAnchorElement>(
    'footer a[href="/search"]',
  )!;
  await act(async () => search.click());
  expect(location.pathname).toBe('/search');
  expect(location.search).toBe('');
  expect(document.activeElement).toBe(main);
  expect(main.scrollIntoView).toHaveBeenCalledWith({ block: 'start' });
});
