import { resourceId } from './discoveryRequest';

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
        if (
          !item ||
          item.cityCode !== cityCode ||
          typeof item.providerId !== 'string' ||
          !resourceId.test(item.providerId) ||
          (owner && item.sourceSquadId !== owner)
        )
          return false;

        // A search result is not a usable stay unless the same provider's read-only room
        // list and representative room detail work in this market as well.
        const path = '/api/providers/' + item.providerId + '/rooms';
        const market = '?' + new URLSearchParams({ cityCode });
        const list = await fetcher(path + market, {
          signal: controller.signal,
        });
        if (!list.ok) return false;
        const catalogue = await list.json();
        if (
          catalogue?.providerId !== item.providerId ||
          !Array.isArray(catalogue.rooms)
        )
          return false;
        const room = catalogue.rooms[0];
        if (!isCatalogueRoom(room)) return false;
        const detail = await fetcher(path + '/' + room.roomId + market, {
          signal: controller.signal,
        });
        if (!detail.ok) return false;
        const found = await detail.json();
        return (
          isCatalogueRoom(found) &&
          found.roomId === room.roomId &&
          found.branchId === room.branchId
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

// These readiness requests carry no dates or booking intent: they must receive a catalogue room,
// not dated stock or an unrelated success response. The customer's normal route still validates
// the complete room payload before presenting any stay.
function isCatalogueRoom(
  room: unknown,
): room is { roomId: string; branchId?: string } {
  if (!room || typeof room !== 'object') return false;
  const value = room as Record<string, unknown>;
  return (
    typeof value.roomId === 'string' &&
    resourceId.test(value.roomId) &&
    (value.branchId === undefined ||
      (typeof value.branchId === 'string' &&
        resourceId.test(value.branchId))) &&
    value.stockBasis === 'CATALOGUE' &&
    typeof value.roomName === 'string' &&
    value.roomName.trim() !== '' &&
    typeof value.listedQuantity === 'number' &&
    Number.isInteger(value.listedQuantity) &&
    value.listedQuantity >= 0
  );
}
