import { expect, test, vi } from 'vitest';
import { readSharedMarkets, countryName } from './destinations';

const city = {
  cityCode: 'TH-BKK',
  countryCode: 'TH',
  name: 'Bangkok',
  timeZone: 'Asia/Bangkok',
  squadCode: 'SQUAD-9',
};
test('registered markets replace the disconnected shortcut and keep their local day', async () => {
  vi.stubEnv('VITE_PMS_MARKETS', JSON.stringify([city]));
  vi.resetModules();
  try {
    const { marketFor, resolveName, suggestions, countryChoices } =
      await import('./destinations');
    const { localToday } = await import('./DateRange');
    expect(marketFor('VN-HAN')).toBeUndefined();
    expect(marketFor('TH-BKK')?.country).toBe('TH');
    expect(countryChoices).toContain('TH');
    expect(resolveName('bangkok')?.cityCode).toBe('TH-BKK');
    expect(suggestions('Thailand')[0]?.city).toBe('Bangkok');
    expect(localToday('TH-BKK', new Date('2027-01-01T17:15:00Z'))).toBe(
      '2027-01-02',
    );
  } finally {
    vi.unstubAllEnvs();
    vi.resetModules();
  }
});
test('allow only registered public PMS cities and known owners', () => {
  expect(countryName('DE')).toBe('Germany');
  expect(countryName('FR')).toBe('France');
  expect(readSharedMarkets('[]')).toEqual([]);
  expect(
    readSharedMarkets(
      JSON.stringify([
        {
          ...city,
          cityCode: 'FR-PAR',
          countryCode: 'FR',
          name: 'Paris',
          timeZone: 'Europe/Paris',
          squadCode: 'SQUAD-4',
        },
      ]),
    )[0]?.city,
  ).toBe('Paris');
  for (const data of [
    {},
    [null],
    [city, city],
    [{ ...city, squadCode: 'SQUAD-4' }],
    [{ ...city, timeZone: 'Invalid/Zone' }],
    [{ ...city, countryCode: 'KR' }],
    [{ ...city, cityCode: 'JP-TYO', countryCode: 'JP' }],
  ]) {
    expect(() => readSharedMarkets(JSON.stringify(data))).toThrow();
  }
});

test('Testing exposes PP and PMS cities with their countries and regions', async () => {
  vi.stubEnv('VITE_TESTING_MARKETS', 'true');
  vi.resetModules();
  try {
    const { marketFor, countryChoices, suggestions } =
      await import('./destinations');
    expect(countryChoices).toEqual(
      expect.arrayContaining(['JP', 'KR', 'VN', 'TH', 'FR', 'DE']),
    );
    expect(marketFor('JP-SPK')).toMatchObject({
      city: 'Sapporo',
      region: 'Hokkaido',
      hasSampleStays: true,
    });
    expect(marketFor('VN-DLI')).toMatchObject({
      city: 'Da Lat (Lam Dong)',
      region: 'Lam Dong',
    });
    expect(marketFor('FR-PAR')).toMatchObject({ city: 'Paris', country: 'FR' });
    expect(marketFor('DE-BER')).toMatchObject({
      city: 'Berlin',
      country: 'DE',
    });
    expect(
      suggestions('Thailand').some((city) => city.cityCode === 'TH-HKT'),
    ).toBe(true);
  } finally {
    vi.unstubAllEnvs();
    vi.resetModules();
  }
});
