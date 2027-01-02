import { expect, test } from 'vitest';
import { parseEventMarkets } from './eventMarkets';

const osaka = 'JP-OSA\tOsaka\tAsia/Tokyo';
const busan = 'KR-PUS\tBusan\tAsia/Seoul';

test('parses a canonical PP directory with either LF or CRLF row endings', () => {
  for (const ending of ['\n', '\r\n']) {
    expect(parseEventMarkets([osaka, busan, ''].join(ending))).toEqual([
      {
        cityCode: 'JP-OSA',
        city: 'Osaka',
        country: 'JP',
        timeZone: 'Asia/Tokyo',
      },
      {
        cityCode: 'KR-PUS',
        city: 'Busan',
        country: 'KR',
        timeZone: 'Asia/Seoul',
      },
    ]);
  }
});

test.each([
  ['empty snapshot', ''],
  ['missing columns', 'JP-OSA'],
  ['invalid code', 'JP-OS\tOsaka\tAsia/Tokyo'],
  ['foreign market', 'VN-HAN\tHanoi\tAsia/Ho_Chi_Minh'],
  ['blank row', `${osaka}\n\n${busan}`],
  ['blank last row', `${osaka}\n\n`],
  ['blank name', 'JP-OSA\t\tAsia/Tokyo'],
  ['noncanonical whitespace', 'JP-OSA\t Osaka\tAsia/Tokyo'],
  ['oversized name', `JP-OSA\t${'x'.repeat(101)}\tAsia/Tokyo`],
  ['wrong local zone', 'JP-OSA\tOsaka\tAsia/Seoul'],
  ['unknown zone', 'KR-PUS\tBusan\tUTC'],
  ['extra blank column', `${osaka}\t`],
  ['duplicate code', `${osaka}\nJP-OSA\tOther city\tAsia/Tokyo`],
])('rejects %s without accepting a partial city directory', (_, raw) => {
  expect(() => parseEventMarkets(raw)).toThrow(
    'Invalid pinned Provider market directory',
  );
});
