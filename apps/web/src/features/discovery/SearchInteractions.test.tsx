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
  navigate.mockClear();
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
  await act(() => root.render(<DiscoveryHome href="/" navigate={navigate} />));

  const dates = [
    ['checkInDate', '2030-06-23', '23/06/2030'],
    ['checkOutDate', '2030-06-25', '25/06/2030'],
  ] as const;
  for (const [name, isoDate, displayDate] of dates) {
    const field = input(name);
    const display = field.nextElementSibling;
    const setValue = Object.getOwnPropertyDescriptor(
      HTMLInputElement.prototype,
      'value',
    )!.set!;
    async function change(value: string) {
      setValue.call(field, value);
      await act(() => {
        field.dispatchEvent(new Event('input', { bubbles: true }));
      });
    }

    expect(display?.textContent).toBe('dd/mm/yyyy');
    await change(isoDate);
    expect(display?.textContent).toBe(displayDate);
    expect(new FormData(field.form!).get(name)).toBe(isoDate);
    await change('');
    expect(display?.textContent).toBe('dd/mm/yyyy');
    expect(new FormData(field.form!).get(name)).toBe('');
  }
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
  input('checkInDate').value = '2027-01-12';
  await click('button[type=submit]');
  expect(document.activeElement).toBe(input('checkOutDate'));
  expect(navigate).not.toHaveBeenCalled();
  input('checkOutDate').value = '2027-01-15';
  await click('.discovery-cities button:last-child');
  expect(navigate).toHaveBeenLastCalledWith(
    expect.stringContaining(
      'city=Seoul&country=KR&cityCode=KR-SEL&checkInDate=2027-01-12&checkOutDate=2027-01-15&roomQuantity=1&adults=4',
    ),
  );
});

test('choosing Seoul updates the scene and party controls respect the minimums', async () => {
  await act(() => root.render(<DiscoveryHome href="/" navigate={navigate} />));
  await act(() =>
    host.querySelector<HTMLInputElement>('[role=combobox]')!.focus(),
  );
  await click('[role=option]:nth-child(2)');
  expect(host.querySelector('picture img')?.getAttribute('src')).toContain(
    'seoul',
  );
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

test('results lead with the stay, cancel restores it, editing preserves filters', async () => {
  await render(stay + '&amenities=KITCHEN');
  expect(host.textContent).toContain('4 guests · 2 rooms');
  expect(input('adults')).toBeNull();
  await click('[aria-expanded]');
  await click('[aria-label="Decrease adults"]');
  await click('.cancel-stay');
  expect(navigate).not.toHaveBeenCalled();
  await click('[aria-expanded]');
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
  const dialog = host.querySelector('dialog')!;
  dialog.showModal = () => {
    dialog.open = true;
  };
  dialog.close = () => {
    dialog.open = false;
    dialog.dispatchEvent(new Event('close'));
  };
  await click('[aria-haspopup=dialog]');
  expect(dialog.open).toBe(true);
  await click('[value="KITCHEN"]');
  await click('dialog .discovery-filter-title button');
  await click('[aria-haspopup=dialog]');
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
        providerId: /^[0-9a-f-]{36}$/i.test(providerId)
          ? providerId
          : `00000000-0000-4000-8000-${providerId.charCodeAt(0).toString(16).padStart(12, '0')}`,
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
