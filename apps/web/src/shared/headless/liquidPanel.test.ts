import { expect, test } from 'vitest';
import {
  easeInOut,
  formPresence,
  liquidFrame,
  panelEdges,
} from './liquidPanel';

test('the panel rests on one side, covers the whole card halfway, then rests on the other', () => {
  expect(panelEdges(0)).toEqual({ start: 44, end: 116 });
  const covered = panelEdges(0.5);
  expect(covered.start).toBeLessThan(0);
  expect(covered.end).toBeGreaterThan(100);
  expect(panelEdges(1)).toEqual({ start: -16, end: 56 });
  // Out-of-range progress is held at the ends.
  expect(panelEdges(-1)).toEqual(panelEdges(0));
  expect(panelEdges(2)).toEqual(panelEdges(1));
});

test('the moving edge advances steadily, so the pour never stalls or reverses', () => {
  let previous = panelEdges(0);
  for (let p = 0.05; p <= 0.5; p += 0.05) {
    const next = panelEdges(p);
    expect(next.start).toBeLessThan(previous.start);
    previous = next;
  }
  for (let p = 0.55; p <= 1; p += 0.05) {
    const next = panelEdges(p);
    expect(next.end).toBeLessThan(previous.end);
    previous = next;
  }
});

test('easing starts and ends gently and is symmetric', () => {
  expect(easeInOut(0)).toBe(0);
  expect(easeInOut(1)).toBe(1);
  expect(easeInOut(0.5)).toBeCloseTo(0.5);
  expect(easeInOut(0.1)).toBeLessThan(0.1);
  expect(easeInOut(0.9)).toBeGreaterThan(0.9);
  expect(easeInOut(0.3) + easeInOut(0.7)).toBeCloseTo(1);
});

test('the mint wave shows only while the panel moves, and spreads with speed', () => {
  const resting = liquidFrame(0, 0);
  expect(resting.wave).not.toBe(resting.panel);
  const start = (path: string) => Number(path.split(' ')[0]!.slice(1));
  expect(start(resting.wave)).toBeCloseTo(start(resting.panel), 0);
  const slow = liquidFrame(0.3, 0.5);
  const fast = liquidFrame(0.3, 2.5);
  expect(start(fast.panel) - start(fast.wave)).toBeGreaterThan(
    start(slow.panel) - start(slow.wave),
  );
  expect(fast.panel).toMatch(/^M[-\d. ]+ C[-\d. ]+ L[-\d. ]+ C[-\d. ]+ Z$/);
});

test('the outgoing form is gone before the swap and the new one arrives as the panel withdraws', () => {
  expect(formPresence(0)).toEqual({ opacity: 1, shift: 0 });
  expect(formPresence(0.4).opacity).toBe(0);
  expect(formPresence(0.5).opacity).toBe(0);
  expect(formPresence(0.6).opacity).toBe(0);
  expect(formPresence(0.8).opacity).toBeGreaterThan(0);
  expect(formPresence(1)).toEqual({ opacity: 1, shift: 0 });
  expect(formPresence(0.2).shift).toBeGreaterThan(0);
});
