const photos: Readonly<Partial<Record<string, string>>> = {
  'JP-TYO': 'tokyo-market',
  'KR-SEL': 'seoul-market',
  'VN-HAN': 'hanoi',
  'TH-BKK': 'bangkok',
  'FR-PAR': 'paris',
  'DE-BER': 'berlin',
  'JP-KYO': 'kyoto',
  'JP-OSA': 'osaka',
  'KR-PUS': 'busan',
  'KR-CJU': 'jeju',
};

export function destinationPhoto(cityCode: string) {
  const file = photos[cityCode];
  return file ? '/discovery/destinations/' + file : undefined;
}
