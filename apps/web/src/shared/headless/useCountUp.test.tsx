// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, expect, test, vi } from 'vitest';
import { useCountUp } from './useCountUp';

function Count({ to }: { to: number }) {
  return <output>{useCountUp(to)}</output>;
}

afterEach(() => vi.unstubAllGlobals());

test('a changed total counts up and lands on the exact value', async () => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  vi.stubGlobal('matchMedia', () => ({ matches: false }));
  let clock = 0;
  const frames: FrameRequestCallback[] = [];
  vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) =>
    frames.push(cb),
  );
  vi.stubGlobal('cancelAnimationFrame', () => {});
  vi.spyOn(performance, 'now').mockImplementation(() => clock);
  const host = document.createElement('div');
  const root = createRoot(host);
  await act(async () => root.render(<Count to={10} />));
  expect(host.textContent).toBe('10');
  await act(async () => root.render(<Count to={110} />));
  clock = 300;
  await act(async () => frames.shift()!(clock));
  const mid = Number(host.textContent);
  expect(mid).toBeGreaterThan(10);
  expect(mid).toBeLessThan(110);
  clock = 700;
  await act(async () => frames.shift()!(clock));
  expect(host.textContent).toBe('110');
  act(() => root.unmount());
});
