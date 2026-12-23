// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, expect, test, vi } from 'vitest';
import { ReadStatus } from './ReadStatus';

afterEach(() => vi.restoreAllMocks());

function mount(error: 'unavailable' | 'invalid' | 'unauthorized') {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  const container = document.body.appendChild(document.createElement('div'));
  const root = createRoot(container);
  act(() => root.render(<ReadStatus error={error} retry={vi.fn()} />));
  return {
    container,
    unmount: () => {
      act(() => root.unmount());
      container.remove();
    },
  };
}

test.each(['unavailable', 'invalid', 'unauthorized'] as const)(
  'announces a %s read error as an alert',
  (error) => {
    const view = mount(error);
    expect(view.container.querySelector('[role="alert"]')).not.toBeNull();
    view.unmount();
  },
);

test('explains an unavailable read while offline and keeps retry available', () => {
  vi.spyOn(window.navigator, 'onLine', 'get').mockReturnValue(false);
  const view = mount('unavailable');
  expect(view.container.textContent).toContain('You’re offline');
  expect(view.container.querySelector('button')?.textContent).toBe('Retry');
  view.unmount();
});
