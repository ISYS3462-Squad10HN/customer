// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { DiscoverySearch, DiscoveryHome } from './SearchPages';

const stay =
  '/search?city=Tokyo&country=JP&cityCode=JP-TYO&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=2&adults=3&children=1';
const navigate = vi.fn();
const host = document.createElement('div');
let root: ReturnType<typeof createRoot>;
const input = (name: string) =>
  host.querySelector<HTMLInputElement>('[name="' + name + '"]')!;
async function click(selector: string) {
  await act(() => host.querySelector<HTMLElement>(selector)!.click());
}
async function render(href: string) {
  await act(() =>
    root.render(<DiscoverySearch href={href} navigate={navigate} />),
  );
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2026-12-15T03:00:00Z'));
  document.body.append(host);
  root = createRoot(host);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('matchMedia', () => ({
    matches: false,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
  vi.stubGlobal(
    'fetch',
    vi.fn(async () =>
      Response.json({ items: [], nextCursor: null, hasMore: false }),
    ),
  );
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  navigate.mockClear();
  vi.useRealTimers();
});

test('an unseeded city offers same-country alternatives with the stay and filters intact', async () => {
  await render(
    stay.replace('Tokyo', 'Abashiri').replace('JP-TYO', 'JP-AAA') +
      '&amenities=FREE_WIFI',
  );
  const links = host.querySelectorAll<HTMLAnchorElement>(
    '.discovery-alternatives a',
  );
  expect(links.length).toBe(3);
  expect(links[0]?.getAttribute('href')).toBe(stay + '&amenities=FREE_WIFI');
  await render(stay);
  expect(host.querySelector('.discovery-alternatives')).toBeNull();
});

test('an old link keeps the city editable and makes no search request', async () => {
  await render(stay.replaceAll('2027-', '2020-'));
  expect(fetch).not.toHaveBeenCalled();
  expect(input('cityCode').value).toBe('JP-TYO');
  expect(host.querySelector('[role=alert]')?.textContent).toContain('today');
  await click('button[type=submit]');
  expect(navigate).not.toHaveBeenCalled();
});

test('retry focuses the new error and then the recovered search status', async () => {
  vi.mocked(fetch)
    .mockResolvedValueOnce(new Response(null, { status: 503 }))
    .mockResolvedValueOnce(new Response(null, { status: 503 }));
  await render(stay);
  await click('.discovery-search-error button');
  expect(document.activeElement?.getAttribute('role')).toBe('alert');
  await click('.discovery-search-error button');
  expect(document.activeElement?.textContent).toContain('No rooms found');
});

test('both stay fields display day-first dates and submit their original ISO values', async () => {
  await render(stay);
  expect(
    Array.from(
      host.querySelectorAll('.date-launch span'),
      (n) => n.textContent,
    ),
  ).toEqual(['12/01/2027', '15/01/2027']);
  const data = new FormData(input('checkInDate').form!);
  expect(data.get('checkInDate')).toBe('2027-01-12');
  expect(data.get('checkOutDate')).toBe('2027-01-15');
});

test('a typed destination must resolve and keyboard selection replaces any stale city', async () => {
  await act(() =>
    root.render(
      <DiscoveryHome
        href={stay.replace('/search?', '/?')}
        navigate={navigate}
      />,
    ),
  );
  const field = host.querySelector<HTMLInputElement>('[role=combobox]')!;
  async function type(text: string) {
    Object.getOwnPropertyDescriptor(
      HTMLInputElement.prototype,
      'value',
    )!.set!.call(field, text);
    await act(() => {
      field.dispatchEvent(new Event('input', { bubbles: true }));
    });
  }
  async function key(key: string) {
    await act(() => {
      field.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true }));
    });
  }
  await act(() => field.focus());
  await click('[role=combobox]');
  await type('Goseong-gun');
  expect(field.checkValidity()).toBe(false);
  expect(input('cityCode').value).toBe('');
  await click('button[type=submit]');
  expect(navigate).not.toHaveBeenCalled();
  await key('ArrowDown');
  await key('ArrowDown');
  await key('ArrowUp');
  await key('Enter');
  expect(field.value).toBe('Goseong-gun, Gangwon-do');
  await type('not-a-city');
  expect(host.textContent).toContain('No matches');
  await key('Escape');
  expect(field.getAttribute('aria-expanded')).toBe('false');
  await type('Japan');
  const first = host.querySelector('[role=option]')!;
  expect(first.getAttribute('aria-posinset')).toBe('1');
  expect(Number(first.getAttribute('aria-setsize'))).toBeGreaterThan(25);
  await act(() => {
    host.querySelector('[role=listbox]')!.dispatchEvent(new Event('scroll'));
  });
  expect(host.querySelectorAll('[role=option]').length).toBeGreaterThan(25);
  await type('Kyoto');
  await act(() => field.blur());
  await click('button[type=submit]');
  expect(navigate).toHaveBeenLastCalledWith(
    expect.stringContaining(
      'city=Kyoto&country=JP&cityCode=JP-KYO&checkInDate=2027-01-12',
    ),
  );
});

test('clearing a selected stay updates the display and both ISO form fields', async () => {
  await act(() =>
    root.render(
      <DiscoveryHome
        href={stay.replace('/search?', '/?')}
        navigate={navigate}
      />,
    ),
  );
  const display = host.querySelector('.date-launch span')!;
  expect(display.textContent).toBe('12/01/2027');
  const dialog = host.querySelector<HTMLDialogElement>('.range-dialog')!;
  dialog.showModal = () => dialog.setAttribute('open', '');
  dialog.close = () => dialog.removeAttribute('open');
  await click('.date-launch');
  await click('.clear-range');
  expect(display.textContent).toBe('dd/mm/yyyy');
  const data = new FormData(input('checkInDate').form!);
  expect(data.get('checkInDate')).toBe('');
  expect(data.get('checkOutDate')).toBe('');
});

test('Home shortcuts browse the city immediately and preserve entered stay details', async () => {
  await act(() => root.render(<DiscoveryHome href="/" navigate={navigate} />));
  await click('[aria-label="Increase adults"]');
  await click('[aria-label="Increase adults"]');
  for (const card of host.querySelectorAll('.discovery-cities button')) {
    expect(card.getAttribute('aria-label')).toContain(card.textContent);
  }
  await click('.discovery-cities button');
  expect(navigate).toHaveBeenLastCalledWith(
    '/search?city=Tokyo&country=JP&cityCode=JP-TYO&roomQuantity=1&adults=4&children=0',
  );
  navigate.mockClear();
  const calendar = host.querySelector<HTMLDialogElement>('.range-dialog')!;
  calendar.showModal = () => {
    calendar.open = true;
  };
  calendar.close = () => {
    calendar.open = false;
  };
  await click('.date-launch');
  await click('[aria-label="Next month"]');
  await click('[data-date="2027-01-12"]');
  expect(
    host.querySelector<HTMLButtonElement>('.range-bottom .rs-button')!.disabled,
  ).toBe(true);
  await click('[data-date="2027-01-15"]');
  expect(calendar.textContent).toContain('3 nights');
  await click('.range-bottom .rs-button');
  expect(input('checkInDate').value).toBe('2027-01-12');
  expect(navigate).not.toHaveBeenCalled();
  await click('.discovery-cities button:last-child');
  expect(navigate).toHaveBeenLastCalledWith(
    expect.stringContaining(
      'city=Seoul&country=KR&cityCode=KR-SEL&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=1&adults=4',
    ),
  );
});

test('choosing Seoul updates room suggestions without replacing the Home hero', async () => {
  await act(() => root.render(<DiscoveryHome href="/" navigate={navigate} />));
  await act(() =>
    host.querySelector<HTMLInputElement>('[role=combobox]')!.focus(),
  );
  await click('[role=option]:nth-child(2)');
  expect(host.querySelector('picture img')?.getAttribute('src')).toBe(
    '/discovery/home/next-stay-1280.webp',
  );
  expect(
    host.querySelector('.room-ideas')?.previousElementSibling?.textContent,
  ).toContain('Search in Seoul');
  await click('[aria-label="Decrease adults"]');
  expect(
    host.querySelector<HTMLButtonElement>('[aria-label="Decrease adults"]')
      ?.disabled,
  ).toBe(true);
  expect(
    host.querySelector<HTMLButtonElement>('[aria-label="Decrease children"]')
      ?.disabled,
  ).toBe(true);
  await click('[aria-label="Increase children"]');
  await click('[aria-label="Increase rooms"]');
  expect(host.querySelector('.party-trigger')?.textContent).toContain(
    '2 guests · 2 rooms',
  );
  await click('button[type=submit]');
  expect(navigate).toHaveBeenLastCalledWith(
    '/search?city=Seoul&country=KR&cityCode=KR-SEL&roomQuantity=2&adults=1&children=1',
  );
});

test('results expose stay editing immediately and preserve filters', async () => {
  await render(stay + '&amenities=KITCHEN');
  expect(host.textContent).toContain('4 guests · 2 rooms');
  expect(host.textContent).not.toContain('Edit search');
  expect(input('adults').value).toBe('3');
  await click('[aria-label="Decrease adults"]');
  await click('.discovery-stay-form button[type=submit]');
  expect(navigate).toHaveBeenCalledWith(
    stay.replace('adults=3', 'adults=2') + '&amenities=KITCHEN',
  );
});

test('apply, remove one of two amenities, and clear filters preserve the stay', async () => {
  await render(stay);
  await click('[value="FREE_WIFI"]');
  await click('[value="KITCHEN"]');
  input('q').value = ' Tokyo ';
  await click('.discovery-filters button[type=submit]');
  const filtered = stay + '&q=Tokyo&amenities=FREE_WIFI&amenities=KITCHEN';
  expect(navigate).toHaveBeenLastCalledWith(filtered);
  await render(filtered);
  await click('[aria-label="Remove Wi-Fi"]');
  expect(navigate).toHaveBeenLastCalledWith(
    stay + '&q=Tokyo&amenities=KITCHEN',
  );
  await click('.discovery-filter-actions button[type=button]');
  expect(input('q').value).toBe('');
  await click('.discovery-filters button[type=submit]');
  expect(navigate).toHaveBeenLastCalledWith(stay);
});

test('mobile cancellation discards the draft and returns to the applied filters', async () => {
  vi.stubGlobal('matchMedia', () => ({
    matches: true,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
  await render(stay + '&amenities=KITCHEN');
  const dialog = host.querySelector<HTMLDialogElement>(
    '.discovery-filter-dialog',
  )!;
  dialog.showModal = () => {
    dialog.open = true;
  };
  dialog.close = () => {
    dialog.open = false;
    dialog.dispatchEvent(new Event('close'));
  };
  await click('.discovery-filter-trigger');
  expect(dialog.open).toBe(true);
  await click('[value="KITCHEN"]');
  await click('dialog .discovery-filter-title button');
  await click('.discovery-filter-trigger');
  expect(
    host.querySelector<HTMLInputElement>('[value="KITCHEN"]')!.checked,
  ).toBe(true);
  expect(navigate).not.toHaveBeenCalled();
});

test('a missing sample photo keeps the provider and room link usable', async () => {
  vi.stubEnv('DISCOVERY_FIXTURES', 'true');
  try {
    vi.mocked(fetch).mockResolvedValueOnce(
      Response.json({
        items: [
          {
            providerId: '01a1f640-bc00-7cf6-bcad-121d5cd73070',
            providerName: 'Tokyo Bay Hotel',
            city: 'Tokyo',
            country: 'JP',
            cityCode: 'JP-TYO',
            offeredRoomTypes: ['DOUBLE_BED'],
            category: 'HOTEL',
            stockBasis: 'STAY_AVAILABILITY',
            totalAvailableRooms: 4,
            startingPricePerNight: 58,
          },
        ],
        nextCursor: null,
        hasMore: false,
      }),
    );
    await render(stay);
    const image = host.querySelector<HTMLImageElement>('.property-photo img')!;
    expect(image.src).toContain('stay-2.webp');
    await act(() => {
      image.dispatchEvent(new Event('error'));
    });
    expect(host.querySelector('.property-photo')).toBeNull();
    expect(
      host.querySelector('[aria-label="View rooms at Tokyo Bay Hotel"]'),
    ).not.toBeNull();
  } finally {
    vi.unstubAllEnvs();
  }
});

const providerPage = (providerId: string, nextCursor: string | null) =>
  Response.json({
    items: [
      {
        providerId:
          providerId.length === 36
            ? providerId
            : '01a1f640-bc00-7cf6-bcad-121d5cd7307' +
              (['First', 'Second', 'Third'].indexOf(providerId) + 1),
        providerName: providerId,
        city: 'Tokyo',
        country: 'JP',
        cityCode: 'JP-TYO',
        offeredRoomTypes: ['DOUBLE_BED'],
        category: 'HOTEL',
        stockBasis: 'STAY_AVAILABILITY',
        totalAvailableRooms: 1,
        startingPricePerNight: 55,
      },
    ],
    nextCursor,
    hasMore: !!nextCursor,
  });

test('a retry saves only completed pages and Back restores the selected room link', async () => {
  const id = '01a1f640-bc00-7cf6-bcad-121d5cd73070';
  const requests = vi
    .mocked(fetch)
    .mockResolvedValueOnce(providerPage('First', 'original'))
    .mockResolvedValueOnce(new Response(null, { status: 503 }))
    .mockResolvedValueOnce(providerPage(id, 'unused'))
    .mockResolvedValueOnce(providerPage('First', 'fresh'))
    .mockResolvedValueOnce(providerPage(id, 'third'));
  vi.stubGlobal('scrollBy', vi.fn());
  history.replaceState(null, '', stay);
  try {
    await render(stay);
    await click('.discovery-matches button');
    expect(host.textContent).toContain('Retry loading more');
    expect(host.textContent).toContain('First');
    await click('.discovery-matches button');
    expect(requests.mock.calls[2]?.[0]).toBe(requests.mock.calls[1]?.[0]);
    expect(document.activeElement?.textContent).toBe(id);
    await click('.discovery-provider:last-child a');
    expect(location.pathname).toBe('/providers/' + id + '/rooms');
    await act(() => root.render(null));
    const back = new Promise<void>((resolve) =>
      window.addEventListener('popstate', () => resolve(), { once: true }),
    );
    history.back();
    await back;
    expect(history.state.discoveryPosition).toMatchObject({ id, pages: 2 });
    await render(stay);
    expect(requests.mock.calls[3]?.[0]).not.toContain('cursor');
    expect(requests.mock.calls[4]?.[0]).toContain('cursor=fresh');
    expect(requests).toHaveBeenCalledTimes(5);
    expect(document.activeElement?.getAttribute('href')).toContain(id);
  } finally {
    history.replaceState(null, '', '/');
  }
});

test('returning to a second-page provider uses fresh cursors and restores focus', async () => {
  const id = '01a1f640-bc00-7cf6-bcad-121d5cd73070';
  const requests = vi.mocked(fetch);
  requests
    .mockResolvedValueOnce(providerPage('First', 'fresh'))
    .mockResolvedValueOnce(providerPage(id, null));
  const scroll = vi.fn();
  vi.stubGlobal('scrollBy', scroll);
  history.replaceState(
    {
      discoveryPosition: {
        id,
        pages: 2,
        href: new URL(stay, location.origin).href,
        top: 72,
      },
    },
    '',
    stay,
  );
  try {
    await render(stay);
    expect(requests.mock.calls[0]?.[0]).not.toContain('cursor');
    expect(requests.mock.calls[1]?.[0]).toContain('cursor=fresh');
    expect(document.activeElement?.getAttribute('href')).toContain(id);
    expect(scroll).toHaveBeenCalledWith({ top: -72, behavior: 'instant' });
    history.pushState(null, '', stay + '&q=other');
    await render(stay + '&q=other');
    expect(requests).toHaveBeenCalledTimes(3);
    expect(requests.mock.calls[2]?.[0]).not.toContain('cursor');
  } finally {
    history.replaceState(null, '', '/');
  }
});

test('loading more appends and focuses the next provider, changing filters resets paging', async () => {
  const fetchPage = vi.mocked(fetch);
  fetchPage
    .mockResolvedValueOnce(providerPage('First', 'next'))
    .mockResolvedValueOnce(providerPage('Second', null))
    .mockResolvedValueOnce(providerPage('Third', null));
  await render(stay);
  await click('.discovery-matches button');
  expect(document.activeElement?.textContent).toBe('Second');
  expect(fetchPage.mock.calls[1]?.[0]).toContain('cursor=next');
  await render(stay + '&amenities=KITCHEN');
  expect(fetchPage.mock.calls[2]?.[0]).not.toContain('cursor');
  expect(host.textContent).not.toContain('Second');
  expect(host.textContent).toContain('Third');
});

test('keyboard date selection moves across months, applies and clears both endpoints', async () => {
  await render(stay);
  const dialog = host.querySelector('dialog.range-dialog')!;
  Object.assign(dialog, {
    showModal: () => dialog.setAttribute('open', ''),
    close: () => dialog.removeAttribute('open'),
  });
  await click('.date-launch');
  const press = async (key: string) =>
    act(() => {
      document.activeElement!.dispatchEvent(
        new KeyboardEvent('keydown', { key, bubbles: true }),
      );
    });
  await press('PageUp');
  expect(document.activeElement?.getAttribute('data-date')).toBe('2026-12-15');
  await press('ArrowLeft');
  await press('ArrowRight');
  await press('PageDown');
  expect(document.activeElement?.getAttribute('data-date')).toBe('2027-01-16');
  await click('[aria-label="Previous month"]');
  await click('[data-date="2026-12-29"]');
  expect(
    host.querySelector<HTMLButtonElement>('.range-bottom .rs-button')!.disabled,
  ).toBe(true);
  await click('[aria-label="Next month"]');
  await click('[data-date="2027-01-02"]');
  expect(dialog.textContent).toContain('4 nights');
  await click('.range-bottom .rs-button');
  expect(input('checkInDate').value).toBe('2026-12-29');
  await click('.date-launch + .date-launch');
  await click('.range-pair button');
  await click('.range-pair button:last-child');
  await click('.clear-range');
  expect(input('checkInDate').value).toBe('');
  expect(input('checkOutDate').value).toBe('');
});
test('country and region choices drive room suggestions while a getaway switches city', async () => {
  await act(() => root.render(<DiscoveryHome href="/" navigate={navigate} />));
  await act(() =>
    host.querySelector<HTMLInputElement>('[role=combobox]')!.focus(),
  );
  const country = host.querySelector<HTMLSelectElement>('.place-tools select')!;
  await act(() => {
    country.value = 'JP';
    country.dispatchEvent(new Event('change', { bubbles: true }));
  });
  const region = host.querySelector(
    'select[aria-label=Region]',
  ) as HTMLSelectElement;
  await act(() => {
    region.value = 'Tokyo';
    region.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await click('[role=option]');
  expect(input('cityCode').value).toBe('JP-TYO');
  await click('.room-ideas button');
  expect(navigate.mock.calls.at(-1)?.[0]).toContain('roomTypes=DOUBLE_BED');
  await click('.idea-tabs button:nth-child(2)');
  await click('.idea-scene button');
  expect(navigate.mock.calls.at(-1)?.[0]).toContain('KR-SEL');
  expect(navigate.mock.calls.at(-1)?.[0]).not.toContain('roomTypes');
});

test('the destination list keeps focus on scrollbar use and scrolls only its own options', async () => {
  const frames: FrameRequestCallback[] = [];
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) =>
    frames.push(callback),
  );
  await act(() => root.render(<DiscoveryHome href="/" navigate={navigate} />));
  const combo = host.querySelector<HTMLInputElement>('[role=combobox]')!;
  await act(() => combo.focus());
  const list = host.querySelector<HTMLUListElement>('.destination-menu ul')!;
  const first = list.querySelector('li')!;
  const rect = (top: number, bottom: number) => ({ top, bottom }) as DOMRect;
  list.getBoundingClientRect = () => rect(100, 200);
  first.getBoundingClientRect = () => rect(195, 240);
  const down = () =>
    combo.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true }),
    );
  act(down);
  frames.splice(0).forEach((callback) => callback(0));
  expect(list.scrollTop).toBe(40);
  first.getBoundingClientRect = () => rect(80, 115);
  act(() =>
    combo.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'ArrowUp', bubbles: true }),
    ),
  );
  frames.splice(0).forEach((callback) => callback(16));
  expect(list.scrollTop).toBe(20);

  act(() => {
    list.dispatchEvent(new Event('pointerdown', { bubbles: true }));
    list.focus();
  });
  expect(combo.getAttribute('aria-expanded')).toBe('true');
  act(() =>
    document.body.dispatchEvent(new Event('pointerdown', { bubbles: true })),
  );
  expect(combo.getAttribute('aria-expanded')).toBe('false');
});

test('a failed page keeps its providers, shows a safe reference and retries the same cursor', async () => {
  const page = (id: number) =>
    Response.json({
      items: [
        {
          providerName: 'Stay ' + id,
          providerId: '01a1f640-bc00-7cf6-bcad-121d5cd7307' + id,
          stockBasis: 'STAY_AVAILABILITY',
          city: 'Tokyo',
          country: 'JP',
          cityCode: 'JP-TYO',
          offeredRoomTypes: ['DOUBLE_BED'],
          category: 'HOTEL',
          totalAvailableRooms: 3,
          startingPricePerNight: 40,
        },
      ],
      hasMore: id === 1,
      nextCursor: id === 1 ? 'page2' : null,
    });
  const request = vi
    .mocked(fetch)
    .mockResolvedValueOnce(page(1))
    .mockResolvedValueOnce(
      Response.json(
        { traceId: 'request-1234', message: 'Internal exception' },
        { status: 503 },
      ),
    )
    .mockResolvedValueOnce(page(2));
  await render(stay);
  await click('.discovery-matches button');
  expect(host.textContent).toContain('Stay 1');
  expect(host.textContent).toContain('Reference: request-1234');
  expect(host.textContent).not.toContain('Internal exception');
  await click('.discovery-matches button');
  expect(request.mock.calls[1]?.[0]).toBe(request.mock.calls[2]?.[0]);
  expect(host.textContent).not.toContain('request-1234');
  expect(host.querySelectorAll('.discovery-provider')).toHaveLength(2);
});

test('a three-room Search link omits an unspecified party until the form is submitted', async () => {
  const href = stay.replace(
    'roomQuantity=2&adults=3&children=1',
    'roomQuantity=3',
  );
  await render(href);
  expect(host.textContent).toContain('Stays in Tokyo');
  expect(host.textContent).not.toContain('Choose at least one guest per room');
  expect(fetch).toHaveBeenCalledTimes(1);
  expect(vi.mocked(fetch).mock.calls[0]?.[0]).toBe('/api/providers' + href);
  expect(input('adults').value).toBe('2');
  expect(input('children').value).toBe('0');

  await click('.discovery-stay-form button[type=submit]');
  expect(navigate).not.toHaveBeenCalled();
  expect(document.activeElement).toBe(host.querySelector('.party-trigger'));
  expect(host.textContent).toContain('Choose at least one guest per room');

  await click('[aria-label="Increase adults"]');
  await click('.discovery-stay-form button[type=submit]');
  expect(navigate).toHaveBeenCalledWith(href + '&adults=3&children=0');
});

test('excess rooms focus the party control and can be corrected without losing dates', async () => {
  await render(stay);
  for (let i = 0; i < 3; i++) await click('[aria-label="Increase rooms"]');
  await click('.discovery-stay-form button[type=submit]');
  expect(navigate).not.toHaveBeenCalled();
  expect(document.activeElement).toBe(host.querySelector('.party-trigger'));
  expect(host.textContent).toContain('one guest per room');
  await click('[aria-label="Decrease rooms"]');
  expect(host.textContent).not.toContain('one guest per room');
  await click('.discovery-stay-form button[type=submit]');
  expect(navigate).toHaveBeenCalledWith(
    stay.replace('roomQuantity=2', 'roomQuantity=4'),
  );
});

test.each([
  ['roomQuantity', 'ROOMS_EXCEED_GUESTS', 'Choose at least one guest per room'],
  ['checkOutDate', 'STAY_TOO_LONG', 'Choose a stay of 30 nights or fewer'],
])(
  'explains a typed validation error for %s without offering outage retry',
  async (field, issue, message) => {
    vi.mocked(fetch).mockResolvedValueOnce(
      Response.json(
        { code: 'VALIDATION_FAILED', details: [{ field, issue }] },
        { status: 400 },
      ),
    );
    await render(stay);
    expect(host.querySelector('[role="alert"]')?.textContent).toContain(
      message,
    );
    expect(host.textContent).not.toContain('Retry search');
  },
);

test('the local calendar accepts 30 nights and explains why 31 cannot be applied', async () => {
  await render(stay);
  const dialog = host.querySelector('dialog.range-dialog')!;
  Object.assign(dialog, {
    showModal: () => dialog.setAttribute('open', ''),
    close: () => dialog.removeAttribute('open'),
  });
  await click('.date-launch');
  await click('[data-date="2027-01-12"]');
  await click('[aria-label="Next month"]');
  await click('[data-date="2027-02-12"]');
  const apply = host.querySelector<HTMLButtonElement>(
    '.range-bottom .rs-button',
  )!;
  expect(apply.disabled).toBe(true);
  expect(host.querySelector('dialog [role="alert"]')?.textContent).toContain(
    '30 nights or fewer',
  );
  await click('.range-pair button:last-child');
  await click('[data-date="2027-02-11"]');
  expect(apply.disabled).toBe(false);
});

test.each([
  [
    [{ field: 'cityCode', issue: 'ERR_INVALID_LOCATION' }],
    'Choose a valid destination',
  ],
  [[{ field: 'cursor', issue: 'OTHER' }], 'Check your search criteria'],
  [
    [
      { field: 'cursor', issue: 'ERR_INVALID_CURSOR' },
      { field: 'cityCode', issue: 'ERR_INVALID_LOCATION' },
    ],
    'Choose a valid destination',
  ],
  [
    [
      { field: 'cursor', issue: 'ERR_INVALID_CURSOR' },
      { field: 'q', issue: 'OTHER' },
    ],
    'Check your search criteria',
  ],
] as const)(
  'keeps results after a validation error %o',
  async (details, message) => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(providerPage('First', 'more'))
      .mockResolvedValueOnce(
        Response.json({ code: 'VALIDATION_FAILED', details }, { status: 400 }),
      );
    await render(stay);
    await click('.discovery-matches button');
    expect(host.textContent).toContain('First');
    expect(host.textContent).toContain(message);
    expect(host.textContent).not.toContain('Start search again');
  },
);
test.each(['initial', 'continuation'] as const)(
  'a rejected %s destination returns focus to the existing picker without resetting the stay',
  async (stage) => {
    const rejected = Response.json(
      {
        code: 'VALIDATION_FAILED',
        details: [{ field: 'cityCode', issue: 'ERR_INVALID_LOCATION' }],
      },
      { status: 400 },
    );
    const requests = vi.mocked(fetch);
    if (stage === 'continuation')
      requests.mockResolvedValueOnce(providerPage('First', 'more'));
    requests.mockResolvedValueOnce(rejected);
    await render(stay);
    if (stage === 'continuation') {
      await click('.discovery-matches button');
      expect(host.textContent).toContain('First');
    }
    const change = host.querySelector<HTMLButtonElement>(
      '.discovery-matches button',
    )!;
    expect(change.textContent).toBe('Change destination');
    await click('.discovery-matches button');
    const picker = host.querySelector<HTMLInputElement>('input[role=combobox]');
    expect(document.activeElement).toBe(picker);
    expect(picker?.getAttribute('aria-expanded')).toBe('true');
    expect(
      host.querySelector<HTMLInputElement>('input[name=checkInDate]')?.value,
    ).toBe(
      new URL(stay, 'https://roomscanner.invalid').searchParams.get(
        'checkInDate',
      ),
    );
    expect(navigate).not.toHaveBeenCalled();
    expect(requests).toHaveBeenCalledTimes(stage === 'initial' ? 1 : 2);
  },
);

test.each(['3', new Date('2026-12-15T03:00:03Z').toUTCString()])(
  'preserves the cursor until Retry-After %s',
  async (value) => {
    vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
    vi.setSystemTime(new Date('2026-12-15T03:00:00Z'));
    const requests = vi
      .mocked(fetch)
      .mockResolvedValueOnce(providerPage('First', 'more'))
      .mockResolvedValueOnce(
        new Response(null, { status: 429, headers: { 'Retry-After': value } }),
      )
      .mockResolvedValueOnce(providerPage('Second', null));
    await render(stay);
    await click('.discovery-matches button');
    expect(host.textContent).toContain('First');
    await click('.discovery-matches button');
    expect(requests).toHaveBeenCalledTimes(2);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(3000);
    });
    await click('.discovery-matches button');
    expect(requests.mock.calls[2]?.[0]).toBe(requests.mock.calls[1]?.[0]);
    expect(host.textContent).toContain('Second');
  },
);

test('a local catalogue card offers browsing without promising availability', async () => {
  const page = await providerPage('First', null).json();
  delete page.items[0].totalAvailableRooms;
  Object.assign(page.items[0], { stockBasis: 'CATALOGUE', listedRoomCount: 2 });
  vi.mocked(fetch).mockResolvedValueOnce(Response.json(page));
  await render('/search?city=Tokyo&country=JP&cityCode=JP-TYO');
  expect(host.textContent).toContain('2 rooms listed');
  expect(host.textContent).not.toContain('rooms available');
  expect(host.querySelector('.provider-actions a')).not.toBeNull();
});

test.each([
  ['Second', 'next'],
  ['First', 'different'],
])(
  'a stalled 200 page keeps rows and offers a manual retry (%s)',
  async (name, cursor) => {
    const requests = vi
      .mocked(fetch)
      .mockResolvedValueOnce(providerPage('First', 'next'))
      .mockResolvedValueOnce(providerPage(name!, cursor!))
      .mockResolvedValueOnce(providerPage('Second', null));
    await render(stay);
    await click('.discovery-matches button');
    expect(requests).toHaveBeenCalledTimes(2);
    expect(host.textContent).toContain('First');
    expect(host.textContent).not.toContain('Second');
    expect(host.textContent).toContain('Retry loading more');
    expect(host.textContent).not.toContain('Start search again');
    await click('.discovery-matches button');
    expect(requests.mock.calls[2]?.[0]).toBe(requests.mock.calls[1]?.[0]);
    expect(host.textContent).toContain('Second');
  },
);

test.each([
  ['Hanoi', 'VN-HAN', null],
  ['Seoul', 'KR-SEL', 'FULL_TEXT_V1'],
])(
  'changing a ranked search to %s keeps compatible filters',
  async (city, code, mode) => {
    vi.stubEnv('VITE_PP_FULL_TEXT', 'true');
    await render(stay + '&q=Lotus&matchMode=FULL_TEXT_V1&amenities=FREE_WIFI');
    const field = host.querySelector<HTMLInputElement>('[role=combobox]')!;
    await act(() => field.focus());
    await act(() => {
      Object.getOwnPropertyDescriptor(
        HTMLInputElement.prototype,
        'value',
      )!.set!.call(field, city);
      field.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await click('[role=option]');
    await click('.discovery-stay-form button[type=submit]');
    expect(navigate).toHaveBeenCalledTimes(1);
    const params = new URL(
      navigate.mock.calls[0]![0],
      'https://roomscanner.invalid',
    ).searchParams;
    expect(params.get('cityCode')).toBe(code);
    expect(params.get('matchMode')).toBe(mode);
    expect(params.get('q')).toBe('Lotus');
    expect(params.get('amenities')).toBe('FREE_WIFI');
    expect(params.get('checkInDate')).toBe('2027-01-12');
  },
);

test('full-text is opt-in and applying filters starts a new ranked search', async () => {
  vi.stubEnv('VITE_PP_FULL_TEXT', 'false');
  await render(stay);
  expect(input('matchMode')).toBeNull();
  vi.stubEnv('VITE_PP_FULL_TEXT', 'true');
  await render(stay + '&q=old');
  input('q').value = 'Single Bed Free WiFi Homestay';
  await click('[name=matchMode]');
  await click('[value=FREE_WIFI]');
  await click('.discovery-filters button[type=submit]');
  const href = navigate.mock.calls.at(-1)![0] as string;
  const params = new URL(href, 'https://example.test').searchParams;
  expect(params.get('q')).toBe('Single Bed Free WiFi Homestay');
  expect(params.get('matchMode')).toBe('FULL_TEXT_V1');
  expect(params.get('amenities')).toBe('FREE_WIFI');
  expect(params.get('adults')).toBe('3');
  expect(params.has('cursor')).toBe(false);
  await render(href);
  expect(input('matchMode').checked).toBe(true);
  await click('[name=matchMode]');
  await click('.discovery-filters button[type=submit]');
  expect(navigate.mock.calls.at(-1)![0]).not.toContain('matchMode');
});

function disconnected() {
  return Response.json(
    {
      code: 'SEARCH_UNAVAILABLE',
      message: 'internal message',
      traceId: 'catalogue-1234',
      details: [{ field: 'catalogue', issue: 'NOT_CONNECTED' }],
    },
    { status: 503 },
  );
}

test.each([
  ['Tokyo', 'JP', 'JP-TYO'],
  ['Hanoi', 'VN', 'VN-HAN'],
])(
  'disconnected %s keeps criteria without suggesting another filter',
  async (city, country, code) => {
    vi.mocked(fetch).mockResolvedValueOnce(disconnected());
    await render(
      '/search?city=' +
        city +
        '&country=' +
        country +
        '&cityCode=' +
        code +
        '&q=Lotus&amenities=FREE_WIFI',
    );
    expect(
      host.querySelector('.discovery-matches [role=status]')?.textContent,
    ).toContain('Listings for ' + city + ' are not connected yet');
    expect(host.textContent).not.toMatch(
      /No rooms found|Retry search|internal message|Local demo/,
    );
    expect(input('q').value).toBe('Lotus');
    expect(
      host.querySelector<HTMLInputElement>('[value=FREE_WIFI]')?.checked,
    ).toBe(true);
    expect(navigate).not.toHaveBeenCalled();
  },
);

test('disconnected later page retains confirmed results', async () => {
  vi.mocked(fetch)
    .mockResolvedValueOnce(providerPage('First', 'later'))
    .mockResolvedValueOnce(disconnected());
  await render(stay);
  await click('.discovery-matches button');
  expect(host.textContent).toContain('First');
  expect(host.textContent).toContain('Only the rooms already loaded');
  expect(host.textContent).not.toContain('Retry loading more');
});

test('a generic 503 still offers retry and trace, followed by a genuine empty page', async () => {
  vi.mocked(fetch).mockResolvedValueOnce(
    Response.json(
      {
        code: 'SEARCH_UNAVAILABLE',
        message: 'not connected',
        traceId: 'timeout-12345678',
      },
      { status: 503 },
    ),
  );
  await render(stay);
  expect(host.textContent).toContain('timeout-12345678');
  await click('.discovery-search-error button');
  expect(host.textContent).toContain('No rooms found');
});

test('each page of results is announced as it loads', async () => {
  let release!: (page: Response) => void;
  const page = () => new Promise<Response>((resolve) => (release = resolve));
  vi.mocked(fetch)
    .mockResolvedValueOnce(providerPage('First', 'next'))
    .mockImplementationOnce(page)
    .mockImplementationOnce(page);
  await render(stay);
  const status = host.querySelector('.rs-visually-hidden[role="status"]');
  expect(status?.textContent).toBe('');
  await click('.discovery-matches button');
  expect(status?.textContent).toBe('Loading more providers…');
  await act(async () => release(providerPage('Second', 'next')));
  expect(host.querySelector('.rs-visually-hidden[role="status"]')).toBe(status);
  expect(status?.textContent).toBe('');
  await click('.discovery-matches button');
  // The same element speaks again, with a message that differs from the last one.
  expect(status?.textContent).toBe('Loading more providers…\u00A0');
  await act(async () => release(providerPage('Third', null)));
  expect(host.textContent).toContain('Third');
});
