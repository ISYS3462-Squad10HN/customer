// @vitest-environment jsdom
import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test } from 'vitest';
import { TravelIcon, TravelIllustration } from './TravelGraphics';
import { FooterCoast } from './FooterCoast';

test('travel art leaves accessible names and status announcements to the caller', () => {
  const host = document.createElement('div');
  host.innerHTML = renderToStaticMarkup(
    <>
      <TravelIcon name="stay" />
      <TravelIllustration state="empty" />
      <TravelIllustration state="loading" />
      <TravelIllustration state="error" />
      <FooterCoast />
    </>,
  );
  expect(
    host.querySelectorAll('svg[aria-hidden="true"][focusable="false"]'),
  ).toHaveLength(5);
  expect(host.querySelector('title,[role],[tabindex]')).toBeNull();
});
