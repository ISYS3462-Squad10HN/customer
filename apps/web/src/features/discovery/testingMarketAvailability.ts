// Testing builds advertise the expanded catalogue only after the matching backend answers.
let ready = import.meta.env.MODE === 'test';

export function testingMarketsReady() {
  return ready;
}

export async function initializeTestingMarkets(fetcher: typeof fetch = fetch) {
  if (import.meta.env.VITE_TESTING_MARKETS !== 'true') return;
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 4000);
  try {
    const probes = [
      ['Sapporo', 'JP', 'JP-SPK', ''],
      ['Busan', 'KR', 'KR-PUS', ''],
      ['Hanoi', 'VN', 'VN-HAN', 'SQUAD-9'],
      ['Bangkok', 'TH', 'TH-BKK', 'SQUAD-9'],
      ['Paris', 'FR', 'FR-PAR', 'SQUAD-4'],
      ['Berlin', 'DE', 'DE-BER', 'SQUAD-4'],
    ] as const;
    const results = await Promise.all(
      probes.map(async ([city, country, cityCode, owner]) => {
        const query = new URLSearchParams({
          city,
          country,
          cityCode,
          limit: '1',
        });
        const response = await fetcher('/api/providers/search?' + query, {
          signal: controller.signal,
        });
        if (!response.ok) return false;
        const page: unknown = await response.json();
        if (
          !page ||
          typeof page !== 'object' ||
          !('items' in page) ||
          !Array.isArray(page.items)
        )
          return false;
        const item = page.items[0];
        return (
          !!item &&
          item.cityCode === cityCode &&
          typeof item.providerId === 'string' &&
          (!owner || item.sourceSquadId === owner)
        );
      }),
    );
    ready = results.every(Boolean);
  } catch {
    ready = false;
  } finally {
    clearTimeout(timeout);
    controller.abort();
  }
}
