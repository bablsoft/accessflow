import { describe, expect, it } from 'vitest';
import {
  GRID_TRACKS,
  effectiveWidgetSize,
  nextWidgetSize,
  packWidgetRows,
  tileSpans,
  widgetSpan,
} from './dashboardLayout';

const rowSums = (spans: number[]): number[] => {
  const rows: number[] = [];
  let used = 0;
  for (const span of spans) {
    used += span;
    if (used === GRID_TRACKS) {
      rows.push(used);
      used = 0;
    }
  }
  if (used > 0) rows.push(used);
  return rows;
};

describe('widgetSpan', () => {
  it('maps the four widths onto the 12-track grid on desktop', () => {
    expect(widgetSpan('third', 'desktop')).toBe(4);
    expect(widgetSpan('half', 'desktop')).toBe(6);
    expect(widgetSpan('wide', 'desktop')).toBe(8);
    expect(widgetSpan('full', 'desktop')).toBe(12);
  });

  it('collapses to two columns on a tablet and one on a phone', () => {
    expect(widgetSpan('third', 'tablet')).toBe(6);
    expect(widgetSpan('half', 'tablet')).toBe(6);
    expect(widgetSpan('wide', 'tablet')).toBe(12);
    expect(widgetSpan('full', 'tablet')).toBe(12);
    expect(widgetSpan('third', 'mobile')).toBe(12);
    expect(widgetSpan('half', 'mobile')).toBe(12);
  });
});

describe('nextWidgetSize', () => {
  it('steps third → half → wide → full and wraps on desktop', () => {
    expect(nextWidgetSize('third')).toBe('half');
    expect(nextWidgetSize('half', 'desktop')).toBe('wide');
    expect(nextWidgetSize('wide', 'desktop')).toBe('full');
    expect(nextWidgetSize('full', 'desktop')).toBe('third');
  });

  it('skips sizes that render the same on a tablet, so every click changes the card', () => {
    expect(nextWidgetSize('third', 'tablet')).toBe('wide');
    expect(nextWidgetSize('half', 'tablet')).toBe('wide');
    expect(nextWidgetSize('wide', 'tablet')).toBe('third');
    expect(nextWidgetSize('full', 'tablet')).toBe('third');
  });

  it('has nowhere to go on a phone, where every size is the full row', () => {
    expect(nextWidgetSize('half', 'mobile')).toBe('half');
  });
});

describe('effectiveWidgetSize', () => {
  it('names a width by how it renders on the tier', () => {
    expect(effectiveWidgetSize('wide', 'desktop')).toBe('wide');
    expect(effectiveWidgetSize('third', 'desktop')).toBe('third');
    expect(effectiveWidgetSize('third', 'tablet')).toBe('half');
    expect(effectiveWidgetSize('wide', 'tablet')).toBe('full');
    expect(effectiveWidgetSize('half', 'mobile')).toBe('full');
  });
});

describe('packWidgetRows', () => {
  it('leaves rows that already add up untouched', () => {
    const packed = packWidgetRows([
      { id: 'a', span: 6 },
      { id: 'b', span: 6 },
      { id: 'c', span: 8 },
      { id: 'd', span: 4 },
      { id: 'e', span: 12 },
    ]);
    expect(packed.map((w) => w.span)).toEqual([6, 6, 8, 4, 12]);
  });

  it('widens the last widget of a row the next one does not fit into', () => {
    const packed = packWidgetRows([
      { id: 'a', span: 8 },
      { id: 'b', span: 6 },
      { id: 'c', span: 6 },
    ]);
    expect(packed).toEqual([
      { id: 'a', span: 12 },
      { id: 'b', span: 6 },
      { id: 'c', span: 6 },
    ]);
  });

  it('widens a trailing orphan to the full row', () => {
    const packed = packWidgetRows([
      { id: 'a', span: 6 },
      { id: 'b', span: 6 },
      { id: 'c', span: 4 },
    ]);
    expect(packed[2]).toEqual({ id: 'c', span: 12 });
  });

  it('closes a row of thirds that came up one short', () => {
    const packed = packWidgetRows([
      { id: 'a', span: 4 },
      { id: 'b', span: 4 },
      { id: 'c', span: 6 },
    ]);
    expect(packed.map((w) => w.span)).toEqual([4, 8, 12]);
  });

  it('always produces full rows, whatever the mix', () => {
    const spans = [4, 6, 8, 12, 4, 4, 4, 6, 8, 8, 4, 6, 6, 4];
    const packed = packWidgetRows(spans.map((span, i) => ({ id: `w${i}`, span })));
    expect(packed.map((w) => w.id)).toEqual(spans.map((_, i) => `w${i}`));
    for (const sum of rowSums(packed.map((w) => w.span))) expect(sum).toBe(GRID_TRACKS);
  });

  it('clamps out-of-range spans and handles an empty list', () => {
    expect(packWidgetRows([])).toEqual([]);
    expect(packWidgetRows([{ id: 'a', span: 40 }])).toEqual([{ id: 'a', span: 12 }]);
    expect(packWidgetRows([{ id: 'a', span: 0 }])).toEqual([{ id: 'a', span: 12 }]);
  });

  it('does not mutate its input', () => {
    const input = [{ id: 'a', span: 4 }];
    packWidgetRows(input);
    expect(input).toEqual([{ id: 'a', span: 4 }]);
  });
});

describe('tileSpans', () => {
  it('shares tiles evenly between as few rows as possible', () => {
    expect(tileSpans(8, 4)).toEqual([3, 3, 3, 3, 3, 3, 3, 3]);
    expect(tileSpans(7, 4)).toEqual([3, 3, 3, 3, 4, 4, 4]);
    expect(tileSpans(6, 4)).toEqual([4, 4, 4, 4, 4, 4]);
    expect(tileSpans(5, 4)).toEqual([4, 4, 4, 6, 6]);
    expect(tileSpans(4, 4)).toEqual([3, 3, 3, 3]);
    expect(tileSpans(3, 4)).toEqual([4, 4, 4]);
    expect(tileSpans(2, 4)).toEqual([6, 6]);
    expect(tileSpans(1, 4)).toEqual([12]);
  });

  it('never leaves a short row on two-column tiers', () => {
    expect(tileSpans(8, 2)).toEqual([6, 6, 6, 6, 6, 6, 6, 6]);
    expect(tileSpans(3, 2)).toEqual([6, 6, 12]);
    expect(tileSpans(5, 2)).toEqual([6, 6, 6, 6, 12]);
  });

  it('fills every row for any count', () => {
    for (let count = 1; count <= 8; count += 1) {
      for (const perRow of [2, 4]) {
        const spans = tileSpans(count, perRow);
        expect(spans).toHaveLength(count);
        for (const sum of rowSums(spans)) expect(sum).toBe(GRID_TRACKS);
      }
    }
  });

  it('returns nothing for no tiles and tolerates a silly cap', () => {
    expect(tileSpans(0, 4)).toEqual([]);
    expect(tileSpans(2, 0)).toEqual([12, 12]);
    expect(tileSpans(8, 99)).toEqual([3, 3, 3, 3, 3, 3, 3, 3]);
  });
});
