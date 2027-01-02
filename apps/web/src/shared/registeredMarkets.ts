// Only the public, reviewed PMS-API-01 items belong in the build. The server
// independently checks current registration and ownership before each lookup.
export const owners: Record<string, string> = {
  VN: 'SQUAD-9',
  TH: 'SQUAD-9',
  FR: 'SQUAD-4',
  DE: 'SQUAD-4',
};

export function readSharedMarkets(raw: string) {
  const items: unknown = JSON.parse(raw);
  if (!Array.isArray(items)) throw new Error('Expected PMS city list');
  const seen = new Set<string>();
  return items.map((item) => {
    const { cityCode, countryCode, name, squadCode, timeZone } = item ?? {};
    if (
      typeof cityCode !== 'string' ||
      !/^[A-Z]{2}-[A-Z]{3}$/.test(cityCode) ||
      typeof countryCode !== 'string' ||
      countryCode !== cityCode.slice(0, 2) ||
      !Object.hasOwn(owners, countryCode) ||
      owners[countryCode] !== squadCode ||
      seen.has(cityCode) ||
      typeof name !== 'string' ||
      !name.trim() ||
      name !== name.trim() ||
      [...name].length > 100 ||
      typeof timeZone !== 'string' ||
      !timeZone.includes('/')
    )
      throw new Error('Invalid PMS city registration');
    new Intl.DateTimeFormat('en', { timeZone }).format(0);
    seen.add(cityCode);
    return {
      cityCode,
      country: countryCode,
      city: name,
      region: name,
      native: name,
      timeZone,
    };
  });
}
