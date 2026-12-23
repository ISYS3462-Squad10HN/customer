// @vitest-environment jsdom
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test } from 'vitest';
import { webBuild } from './webBuild';
import { WebReleases } from './WebReleases';

const sha = '0123456789abcdef0123456789abcdef01234567';
const published = '2026-12-21T14:12:09Z';
function render(build: ReturnType<typeof webBuild>) {
  const root = document.createElement('div');
  root.innerHTML = renderToStaticMarkup(<WebReleases build={build} />);
  return root;
}
test('untagged builds never borrow a published version', () => {
  const local = render(webBuild(undefined, undefined, 'bogus'));
  expect(local.querySelector('.web-build')?.textContent).toContain(
    'Local web build',
  );
  const preview = render(webBuild('', undefined, sha));
  expect(preview.querySelector('.web-build')?.textContent).toContain(
    'Web preview · Build 01234567',
  );
  expect(preview.innerHTML).not.toContain(sha);
  expect(preview.querySelector('h1')?.textContent).toBe('Release history');
});
test('published dates stay in UTC and a rollback does not show later notes', () => {
  const root = render(webBuild('web/v0.0.2', '2026-12-20T23:59:59Z', sha));
  expect(root.querySelector('.web-build')?.textContent).toContain('Web v0.0.2');
  expect(root.querySelector('time')?.textContent).toBe('20 Dec 2026');
  expect(root.querySelectorAll('li')).toHaveLength(2);
  expect(root.textContent).not.toContain('v0.0.3');
  expect(root.textContent).toContain('Signing in');
});
test('new tags show up once even before highlights are written', () => {
  const root = render(webBuild('web/v0.0.10', published, sha));
  expect(root.querySelectorAll('li')).toHaveLength(3);
  expect(root.querySelector('.release-meta')?.textContent).toBe(
    'v0.0.1021 Dec 2026',
  );
});
test('invalid release metadata stops the build', () => {
  for (const tag of ['api-gateway/v1.2.3', 'web/v1.02.3', 'web/v1.2.3-rc1'])
    expect(() => webBuild(tag, published, sha)).toThrow();
  expect(() => webBuild('web/v1.2.3', '2026-02-31T00:00:00Z', sha)).toThrow();
  expect(() => webBuild('web/v1.2.3', published, 'unknown')).toThrow();
});

test('published history excludes later releases, deduplicates the current build and never includes raw notes', () => {
  const rows = [
    ['web/v0.0.6', '2026-12-22T11:00:00Z'],
    ['web/v0.0.5', published],
    ['web/v0.0.4', '2026-12-20T20:00:00Z'],
  ];
  const root = render(
    webBuild('web/v0.0.5', published, sha, JSON.stringify(rows)),
  );
  expect(
    Array.from(root.querySelectorAll('strong'), (el) => el.textContent),
  ).toEqual(['v0.0.5', 'v0.0.4']);
  expect(() => webBuild('web/v0.0.5', published, sha, '{}')).toThrow();
  expect(() => webBuild('web/v0.0.5', published, sha, '[[1]]')).toThrow();
  expect(() => webBuild('web/v0.0.5', undefined, sha)).toThrow();
});

test('replaying an old tag retains the prior nine even after many newer publications', () => {
  const rows = Array.from({ length: 21 }, (_, i) => [
    'web/v0.0.' + (i + 1),
    '2026-12-21T' + String(i + 1).padStart(2, '0') + ':00:00Z',
  ]);
  const build = webBuild(
    'web/v0.0.10',
    '2026-12-21T10:00:00Z',
    sha,
    JSON.stringify(rows),
  );
  const page = render(build);
  expect(
    Array.from(page.querySelectorAll('strong'), (item) => item.textContent),
  ).toEqual(Array.from({ length: 10 }, (_, i) => 'v0.0.' + (10 - i)));
  expect(page.querySelector('.web-build')?.textContent).toContain('01234567');
});
test('authoritative empty history never restores deleted highlights or later same-day versions', () => {
  for (const rows of [
    [],
    [
      ['web/v0.0.3', '2026-12-21T15:00:00Z'],
      ['web/v0.0.2', published],
    ],
  ]) {
    const page = render(
      webBuild('web/v0.0.4', published, sha, JSON.stringify(rows)),
    );
    expect(page.querySelectorAll('li')).toHaveLength(1);
    expect(page.textContent).not.toContain('v0.0.1');
  }
});
