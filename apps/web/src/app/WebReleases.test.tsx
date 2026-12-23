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
  expect(local.querySelector('summary')?.textContent).toContain(
    'Local web build',
  );
  const preview = render(webBuild('', undefined, sha));
  expect(preview.querySelector('summary')?.textContent).toContain(
    'Web preview · 01234567',
  );
  expect(preview.innerHTML).not.toContain(sha);
  expect(preview.querySelector('details')?.open).toBe(false);
});
test('published dates stay in UTC and a rollback does not show later notes', () => {
  const root = render(webBuild('web/v0.0.2', '2026-12-20T23:59:59Z', sha));
  expect(root.querySelector('summary')?.textContent).toContain('Web v0.0.2');
  expect(root.querySelector('time')?.textContent).toBe('20 Dec 2026');
  expect(root.querySelectorAll('li')).toHaveLength(2);
  expect(root.textContent).not.toContain('v0.0.3');
  expect(root.textContent).toContain('Signing in');
});
test('new tags show up once even before highlights are written', () => {
  const root = render(webBuild('web/v0.0.10', published, sha));
  expect(root.querySelectorAll('li')).toHaveLength(4);
  expect(root.querySelector('li')?.textContent).toBe('v0.0.1021 Dec 2026');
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
