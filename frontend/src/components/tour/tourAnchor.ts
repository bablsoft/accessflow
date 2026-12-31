/**
 * Marks an element as the target of a tour step: `<div {...tourAnchor('dashboard-tiles')}>`.
 *
 * In a file of its own because the sidebar uses it, and `tourRegistry` reads the sidebar's entries.
 */
export function tourAnchor(anchor: string): { 'data-tour': string } {
  return { 'data-tour': anchor };
}
