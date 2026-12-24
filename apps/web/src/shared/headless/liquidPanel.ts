/**
 * Geometry for the two-sided account card. Progress runs from 0, where the teal panel
 * fills the end side, through 0.5, where it covers the whole card, to 1, where it fills
 * the start side. Paths use a 100 × 100 box that the SVG stretches over the card.
 */

export type LiquidFrame = {
  /** The teal panel. */
  panel: string;
  /** The mint wave that runs just outside the moving edge. */
  wave: string;
};

// Each panel leaves the other side a little more than half, so the curve stays clear of the form.
const REST_START = 44;
const REST_END = 56;
// Far enough outside the box that the curve's bulge never shows at the card's edge.
const OUTSIDE = 16;
const REST_BEND = 6;
const MAX_BEND = 15;
const MAX_WAVE = 5;

const clamp = (value: number, low = 0, high = 1) =>
  Math.min(high, Math.max(low, value));
const lerp = (from: number, to: number, amount: number) =>
  from + (to - from) * amount;
const round = (value: number) => Math.round(value * 100) / 100;

/** Accelerates, then settles: the whole trip from one side to the other. */
export function easeInOut(time: number) {
  const t = clamp(time);
  return t < 0.5 ? 4 * t ** 3 : 1 - (-2 * t + 2) ** 3 / 2;
}

/** Where the panel's two edges sit at a given progress. */
export function panelEdges(progress: number) {
  const p = clamp(progress);
  if (p <= 0.5) {
    return { start: lerp(REST_START, -OUTSIDE, p * 2), end: 100 + OUTSIDE };
  }
  return { start: -OUTSIDE, end: lerp(100 + OUTSIDE, REST_END, (p - 0.5) * 2) };
}

/** One edge as a cubic curve; `direction` 1 runs down the start edge, -1 up the end edge. */
function edge(x: number, bend: number, sway: number, direction: 1 | -1) {
  const b = bend * direction;
  const top = [x + b * 0.55, 0];
  const bottom = [x - b * 0.45 + sway, 100];
  const c1 = [x - b * 1.35 + sway * 0.4, 32];
  const c2 = [x + b * 1.3 + sway, 70];
  const points =
    direction === 1 ? [top, c1, c2, bottom] : [bottom, c2, c1, top];
  const [from, a, c, to] = points.map(([px, py]) => `${round(px!)} ${py}`);
  return { from: from!, curve: `C${a} ${c} ${to}` };
}

function shape(start: number, end: number, bend: number, sway: number) {
  const left = edge(start, bend, sway, 1);
  const right = edge(end, bend, -sway, -1);
  return `M${left.from} ${left.curve} L${right.from} ${right.curve} Z`;
}

/**
 * Paths for one frame. `speed` is progress per second; a faster edge bends further and
 * pushes the mint wave out, so the panel looks poured rather than slid.
 */
export function liquidFrame(progress: number, speed = 0): LiquidFrame {
  const { start, end } = panelEdges(progress);
  const pace = clamp(Math.abs(speed) / 2.5);
  const bend = lerp(REST_BEND, MAX_BEND, pace);
  // The middle of the moving edge trails its ends in the direction of travel.
  const sway = -Math.sign(speed) * pace * 4;
  const spread = pace * MAX_WAVE;
  return {
    panel: shape(start, end, bend, sway),
    wave: shape(start - spread, end + spread, bend * 1.12, sway * 1.4),
  };
}

/**
 * Opacity and offset of the form on show. The outgoing form leaves before the panel
 * covers the card, and the incoming one arrives after it starts to withdraw.
 */
export function formPresence(progress: number) {
  const p = clamp(progress);
  const shown = p < 0.5 ? 1 - p / 0.34 : (p - 0.62) / 0.38;
  const opacity = clamp(shown);
  return { opacity: round(opacity), shift: round((1 - opacity) * 14) };
}
