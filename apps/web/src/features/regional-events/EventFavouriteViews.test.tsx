// @vitest-environment jsdom
import { act } from 'react';
import type { ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, onTestFinished, test, vi } from 'vitest';
import { EventDetailView, EventListView } from './EventFavouriteViews';
import type { FavouriteWrite } from './EventFavouriteViews';

const event = {
  eventId: 'd2f438bd-b0ed-4a8f-bec0-2ac6e27d0003',
  name: 'Seoul Spring Festival',
  description: 'Lantern parade',
  city: 'Seoul',
  country: 'KR',
  cityCode: 'KR-SEL',
  timeZone: 'Asia/Seoul',
  startDate: '2027-04-12',
  endDate: '2027-04-18',
};
const links = {
  events: '/events',
  favourites: '/events/favourites',
  event: (id: string) => '/events/' + id,
};

test('lists visible events with direct links and hides the details of locked entries', () => {
  const markup = renderToStaticMarkup(
    <EventListView
      favourites={false}
      links={links}
      retry={vi.fn()}
      state={{
        status: 'ready',
        value: [
          { ...event, isLocked: false, isFavorite: true },
          { eventId: 'hidden-event', isLocked: true },
        ],
      }}
    />,
  );
  expect(markup).toContain('href="' + links.event(event.eventId) + '"');
  expect(markup).toContain('Saved to favourites');
  expect(markup).toContain('Event details require active Premium.');
  expect(markup).not.toContain('hidden-event');
});

test.each([
  [true, 'No events saved yet.'],
  [false, 'No regional events found.'],
] as const)('shows the empty list for favourites=%s', (favourites, message) => {
  const markup = renderToStaticMarkup(
    <EventListView
      favourites={favourites}
      links={links}
      retry={vi.fn()}
      state={{ status: 'ready', value: [] }}
    />,
  );
  expect(markup).toContain(message);
});

test.each([
  ['loading', 'Loading regional events'],
  ['unavailable', 'temporarily unavailable'],
  ['locked', 'View membership'],
  ['missing', 'no longer available'],
] as const)('renders the %s state without event content', (status, message) => {
  const markup = renderToStaticMarkup(
    <EventDetailView
      state={{ status }}
      write="idle"
      links={links}
      retry={vi.fn()}
      onChangeFavourite={vi.fn()}
    />,
  );
  expect(markup).toContain(message);
  expect(markup).not.toContain(event.name);
  expect(markup).not.toContain('Save to favourites');
  if (status === 'unavailable') expect(markup).toContain('Retry');
});

test.each([
  ['idle', false, 'Save to favourites'],
  ['pending', false, 'Updating favourite'],
  ['saved', true, 'Event saved to favourites.'],
  ['removed', false, 'Event removed from favourites.'],
  ['failed', true, 'The favourite could not be updated.'],
] satisfies [FavouriteWrite, boolean, string][])(
  'shows the %s write without prematurely changing favourite state',
  (write, isFavorite, message) => {
    const markup = renderToStaticMarkup(
      <EventDetailView
        state={{ status: 'ready', value: { event, isFavorite } }}
        write={write}
        links={links}
        retry={vi.fn()}
        onChangeFavourite={vi.fn()}
      />,
    );
    expect(markup).toContain(message);
    expect(markup).toContain(
      isFavorite ? 'Remove from favourites' : 'Save to favourites',
    );
    expect(markup.toLowerCase()).toContain(
      'datetime="' + event.startDate + '"',
    );
    expect(markup).toContain('aria-disabled="' + (write === 'pending') + '"');
  },
);

test('a read-only detail does not assume an admin can favourite the event', () => {
  const markup = renderToStaticMarkup(
    <EventDetailView
      state={{ status: 'ready', value: { event, isFavorite: null } }}
      write="idle"
      links={links}
      retry={vi.fn()}
      onChangeFavourite={vi.fn()}
    />,
  );
  expect(markup).toContain(event.name);
  expect(markup).not.toContain('<button');
});

function mountView() {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const container = document.body.appendChild(document.createElement('div'));
  const root = createRoot(container);
  onTestFinished(() => {
    act(() => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });
  return {
    render(view: ReactNode) {
      act(() => root.render(view));
    },
    activate() {
      const button = container.querySelector('button')!;
      button.focus();
      act(() => button.click());
    },
    container,
  };
}

test.each(['list', 'detail'])(
  'retry keeps focus on the %s heading through loading and recovery',
  (page) => {
    const { render, activate, container } = mountView();
    const retry = vi.fn();
    function show(status: 'unavailable' | 'loading' | 'ready') {
      render(
        page === 'list' ? (
          <EventListView
            favourites
            links={links}
            retry={retry}
            state={status === 'ready' ? { status, value: [] } : { status }}
          />
        ) : (
          <EventDetailView
            links={links}
            retry={retry}
            write="idle"
            onChangeFavourite={vi.fn()}
            state={
              status === 'ready'
                ? { status, value: { event, isFavorite: true } }
                : { status }
            }
          />
        ),
      );
    }
    show('unavailable');
    activate();
    expect(retry).toHaveBeenCalledOnce();
    show('loading');
    expect(document.activeElement).toBe(container.querySelector('h1'));
    show('ready');
    expect(document.activeElement).toBe(container.querySelector('h1'));
  },
);

test('sends the event ID for save and remove, and ignores activation while pending', () => {
  const view = mountView();
  const onChangeFavourite = vi.fn();
  const activate = (write: FavouriteWrite, isFavorite: boolean) => {
    view.render(
      <EventDetailView
        state={{ status: 'ready', value: { event, isFavorite } }}
        write={write}
        links={links}
        retry={vi.fn()}
        onChangeFavourite={onChangeFavourite}
      />,
    );
    view.activate();
  };

  activate('idle', false);
  activate('pending', false);
  activate('saved', true);

  expect(onChangeFavourite.mock.calls).toEqual([
    [event.eventId, true],
    [event.eventId, false],
  ]);
});

test.each([
  ['locked', 'View membership'],
  ['missing', 'no longer available'],
  ['signed-out', 'Sign in'],
] as const)('hides stale detail after a %s response', (write, message) => {
  const markup = renderToStaticMarkup(
    <EventDetailView
      state={{ status: 'ready', value: { event, isFavorite: false } }}
      write={write}
      links={links}
      retry={vi.fn()}
      onChangeFavourite={vi.fn()}
    />,
  );
  expect(markup).toContain(message);
  expect(markup).not.toContain(event.name);
  expect(markup).not.toContain('Save to favourites');
});
