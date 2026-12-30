import type { SavedViewState } from '@/types/api';
import type { ListUrlSpec, ListUrlValues } from '@/utils/listUrlParams';

const VERSION = 1;
const SORT = 'sort';
/** Never part of a view: a stored date range goes stale, and a page belongs to one visit. */
const NOT_IN_VIEW: readonly string[] = ['from', 'to', 'page'];

export interface ParsedView<S extends ListUrlSpec> {
  /** Every parameter a view can hold, so that applying it also clears those the view lacks. */
  params: Partial<ListUrlValues<S>>;
  hiddenColumns: string[];
}

const isObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

const viewParams = (spec: ListUrlSpec) =>
  Object.entries(spec).filter(([name]) => !NOT_IN_VIEW.includes(name));

/** The view that would restore what the list shows now. */
export function captureViewState<S extends ListUrlSpec>(
  values: ListUrlValues<S>,
  hiddenColumns: readonly string[],
  spec: S,
): SavedViewState {
  const filters = viewParams(spec)
    .filter(([name, param]) => name !== SORT && values[name] !== param.fallback)
    .map(([name, param]) => [name, param.format(values[name])]);
  return {
    v: VERSION,
    filters: Object.fromEntries(filters) as Record<string, string>,
    ...(spec[SORT] && { sort: spec[SORT].format(values[SORT]) }),
    hidden_columns: [...hiddenColumns],
  };
}

/**
 * Reads a stored state. It gets the trust of a pasted URL: each value goes through the parser of its
 * parameter, and one that is missing, retired or of the wrong type counts as the default. A state of
 * another version is read the same way, field by field.
 */
export function parseViewState<S extends ListUrlSpec>(raw: unknown, spec: S): ParsedView<S> {
  const state = isObject(raw) ? raw : {};
  const filters = isObject(state.filters) ? state.filters : {};
  const params = viewParams(spec).map(([name, param]) => {
    const value = name === SORT ? state.sort : filters[name];
    return [name, (typeof value === 'string' ? param.parse(value) : undefined) ?? param.fallback];
  });
  const hidden = Array.isArray(state.hidden_columns) ? state.hidden_columns : [];
  return {
    params: Object.fromEntries(params) as Partial<ListUrlValues<S>>,
    hiddenColumns: [...new Set(hidden.filter((key) => typeof key === 'string'))],
  };
}

/**
 * Whether two states show the same list. `hideable` names the columns the user can hide here; any
 * other stored key changes nothing on screen, so it does not count.
 */
export function viewMatches(
  view: unknown,
  current: unknown,
  spec: ListUrlSpec,
  hideable: readonly string[],
): boolean {
  const a = parseViewState(view, spec);
  const b = parseViewState(current, spec);
  return (
    Object.keys(a.params).every((name) => a.params[name] === b.params[name]) &&
    hideable.every((key) => a.hiddenColumns.includes(key) === b.hiddenColumns.includes(key))
  );
}
