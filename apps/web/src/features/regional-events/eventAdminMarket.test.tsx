// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { expect, test, vi } from 'vitest';
import { EventAdminForm } from './EventAdminForm';
import type { EventMarket } from './eventWrite';

test('editing an event never substitutes another market when the catalogue changes', () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const container = document.createElement('div');
  const root = createRoot(container);
  const event = {
    city: 'Seoul',
    cityCode: 'KR-SEL',
    country: 'KR',
    timeZone: 'Asia/Seoul',
    name: 'Festival',
    description: '',
    startDate: '2027-04-12',
    endDate: '2027-04-18',
  };
  const tokyo = {
    city: 'Tokyo',
    cityCode: 'JP-TYO',
    country: 'JP',
    timeZone: 'Asia/Tokyo',
  };
  function render(markets: EventMarket[]) {
    act(() => {
      root.render(
        <EventAdminForm event={event} markets={markets} onSubmit={vi.fn()} />,
      );
    });
  }
  try {
    render([tokyo]);
    const market = container.querySelector('select')!;
    expect(market.value).toBe('');
    expect(market.selectedOptions[0]?.textContent).toBe('Market unavailable');
    expect(market.checkValidity()).toBe(false);
    const name = container.querySelector<HTMLInputElement>('[name="name"]')!;
    name.value = 'Unsaved edit';
    act(() => {
      market.value = tokyo.cityCode;
      market.dispatchEvent(new Event('change', { bubbles: true }));
    });
    render([event, tokyo]);
    expect(market.value).toBe(tokyo.cityCode);
    expect(market.checkValidity()).toBe(true);
    render([event]);
    expect(market.value).toBe('');
    expect(market.checkValidity()).toBe(false);
    expect(name.value).toBe('Unsaved edit');
  } finally {
    act(() => root.unmount());
    vi.unstubAllGlobals();
  }
});

test('Discovery registration cannot enable an event without a dated suggestion route', async () => {
  vi.stubEnv('VITE_TESTING_MARKETS', 'true');
  vi.stubEnv('VITE_PMS_MARKETS', undefined);
  try {
    vi.resetModules();
    expect(
      (await import('./eventMarkets')).markets.map((m) => m.cityCode),
    ).toEqual(expect.arrayContaining(['KR-SEL', 'JP-TYO', 'JP-OSA', 'KR-PUS']));
    vi.stubEnv(
      'VITE_PMS_MARKETS',
      JSON.stringify([
        {
          cityCode: 'FR-PAR',
          countryCode: 'FR',
          name: 'Paris',
          squadCode: 'SQUAD-4',
          timeZone: 'Europe/Paris',
        },
      ]),
    );
    vi.resetModules();
    const { markets } = await import('./eventMarkets');
    const { readEventForm } = await import('./eventWrite');
    const fields = new FormData();
    fields.set('name', 'Festival');
    fields.set('startDate', '2027-03-28');
    fields.set('endDate', '2027-03-29');
    expect(new Set(markets.map((m) => m.cityCode)).size).toBe(1978);
    for (const code of ['JP-OSA', 'KR-PUS']) {
      fields.set('cityCode', code);
      expect(readEventForm(fields, markets)).toMatchObject({
        event: { cityCode: code },
      });
    }
    fields.set('cityCode', 'FR-PAR');
    expect(markets.map((m) => m.cityCode)).toEqual(
      expect.arrayContaining(['KR-SEL', 'JP-TYO', 'JP-OSA', 'KR-PUS']),
    );
    expect(readEventForm(fields, markets)).toMatchObject({ field: 'cityCode' });
    for (const code of ['VN-HAN', 'TH-BKK', 'DE-BER', 'JP-ZZZ']) {
      fields.set('cityCode', code);
      expect(readEventForm(fields, markets)).toMatchObject({
        field: 'cityCode',
      });
    }
  } finally {
    vi.unstubAllEnvs();
    vi.resetModules();
  }
});
