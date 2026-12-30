import { defaultFilter } from 'cmdk';

/** Starts the `value` of every item that came from the server. */
export const ENTITY_VALUE_PREFIX = 'entity:';

/**
 * Below this, cmdk has matched letters scattered over the words: "orders" is in "OAuth providers".
 * Pages are listed first, so Enter would open that page rather than the datasource found below it.
 */
const MIN_PAGE_SCORE = 0.05;

/**
 * Pages and actions are matched on what they say. The server has already matched an entity, often on
 * text its row does not show (a query's SQL), so it always counts, and at one score for all of them
 * the server's order stands. `forceMount` would not do: cmdk leaves such items out of its count and
 * then says there are no results.
 */
export function paletteFilter(value: string, search: string, keywords?: string[]): number {
  if (value.startsWith(ENTITY_VALUE_PREFIX)) return 1;
  const score = defaultFilter(value, search, keywords);
  return score < MIN_PAGE_SCORE ? 0 : score;
}
