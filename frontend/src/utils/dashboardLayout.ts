import { DASHBOARD_WIDGET_SIZES, type DashboardWidgetSize } from '@/store/preferencesStore';

/** Tracks in the dashboard grid; every row of widgets or stat tiles adds up to exactly this. */
export const GRID_TRACKS = 12;

/** Viewport tier the layout is packed for: three, two or one widget column(s). */
export type DashboardTier = 'desktop' | 'tablet' | 'mobile';

const DESKTOP_SPAN: Record<DashboardWidgetSize, number> = {
  third: 4,
  half: 6,
  wide: 8,
  full: 12,
};

/** Tracks a widget of `size` asks for on `tier`, before the row is packed. */
export function widgetSpan(size: DashboardWidgetSize, tier: DashboardTier): number {
  if (tier === 'mobile') return GRID_TRACKS;
  if (tier === 'tablet') return size === 'third' || size === 'half' ? 6 : GRID_TRACKS;
  return DESKTOP_SPAN[size];
}

/**
 * The width the card's resize button moves to next: the following size that actually changes the
 * card's span on `tier`, wrapping from full back to the narrowest. On a tablet a third and a half
 * are the same column, so the button steps half ↔ full there rather than doing nothing twice.
 */
export function nextWidgetSize(
  size: DashboardWidgetSize,
  tier: DashboardTier = 'desktop',
): DashboardWidgetSize {
  const start = DASHBOARD_WIDGET_SIZES.indexOf(size);
  const current = widgetSpan(size, tier);
  for (let step = 1; step < DASHBOARD_WIDGET_SIZES.length; step += 1) {
    const candidate = DASHBOARD_WIDGET_SIZES[(start + step) % DASHBOARD_WIDGET_SIZES.length];
    if (candidate && widgetSpan(candidate, tier) !== current) return candidate;
  }
  return size;
}

const SPAN_SIZE: Record<number, DashboardWidgetSize> = { 4: 'third', 6: 'half', 8: 'wide', 12: 'full' };

/** The width name that describes how a widget of `size` actually renders on `tier`. */
export function effectiveWidgetSize(size: DashboardWidgetSize, tier: DashboardTier): DashboardWidgetSize {
  return SPAN_SIZE[widgetSpan(size, tier)] ?? size;
}

export interface PackedWidget<T extends string> {
  id: T;
  span: number;
}

/**
 * Packs widgets, in order, into full rows. A widget that does not fit starts a new row, and the
 * last widget of a row that came up short is widened to close it — so hiding a widget, a role
 * that lacks one, or any mix of widths never leaves a hole in the grid.
 */
export function packWidgetRows<T extends string>(widgets: PackedWidget<T>[]): PackedWidget<T>[] {
  const packed: PackedWidget<T>[] = [];
  let used = 0;
  const closeRow = () => {
    const last = packed[packed.length - 1];
    if (last && used < GRID_TRACKS) {
      last.span += GRID_TRACKS - used;
    }
    used = 0;
  };
  for (const widget of widgets) {
    const span = Math.min(Math.max(widget.span, 1), GRID_TRACKS);
    if (used + span > GRID_TRACKS) {
      closeRow();
    }
    packed.push({ id: widget.id, span });
    used += span;
    if (used === GRID_TRACKS) {
      used = 0;
    }
  }
  if (used > 0) {
    closeRow();
  }
  return packed;
}

/**
 * Track span for each of `count` stat tiles, laid out in as few rows as `maxPerRow` allows with
 * the tiles shared evenly between them (8 → 4 + 4, 7 → 4 + 3, 5 → 3 + 2): no row ends in an
 * orphan and none leaves empty space.
 */
export function tileSpans(count: number, maxPerRow: number): number[] {
  if (count <= 0) return [];
  const perRowCap = Math.max(1, Math.min(maxPerRow, 4));
  const rows = Math.ceil(count / perRowCap);
  const base = Math.floor(count / rows);
  const extra = count % rows;
  const spans: number[] = [];
  for (let row = 0; row < rows; row += 1) {
    const inRow = base + (row < extra ? 1 : 0);
    for (let i = 0; i < inRow; i += 1) {
      spans.push(GRID_TRACKS / inRow);
    }
  }
  return spans;
}
