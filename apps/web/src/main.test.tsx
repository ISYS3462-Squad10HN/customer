import { afterEach, beforeEach, expect, test, vi } from 'vitest';

const { createRoot, render } = vi.hoisted(() => {
  const render = vi.fn();
  return { render, createRoot: vi.fn(() => ({ render })) };
});

vi.mock('react-dom/client', () => ({ createRoot }));

beforeEach(() => {
  vi.resetModules();
  vi.clearAllMocks();
});

afterEach(() => {
  vi.unstubAllGlobals();
});

test('mounts the application at the expected browser root', async () => {
  const root = {};
  const getElementById = vi.fn(() => root);
  vi.stubGlobal('document', { getElementById });

  await import('./main');

  expect(getElementById).toHaveBeenCalledWith('root');
  expect(createRoot).toHaveBeenCalledWith(root);
  expect(render).toHaveBeenCalledOnce();
});

test('reports a missing root before attempting to mount', async () => {
  vi.stubGlobal('document', { getElementById: vi.fn(() => null) });

  await expect(import('./main')).rejects.toThrow(
    'Customer Portal root is missing',
  );
  expect(createRoot).not.toHaveBeenCalled();
});
