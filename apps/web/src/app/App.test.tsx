import { renderToStaticMarkup } from 'react-dom/server';
import { expect, test } from 'vitest';
import { App } from './App';

test('renders the portal landmark and title', () => {
  const markup = renderToStaticMarkup(<App />);

  expect(markup).toContain('<main');
  expect(markup).toContain('<h1>Customer Portal</h1>');
  expect(markup).toContain('Japan and South Korea');
});
