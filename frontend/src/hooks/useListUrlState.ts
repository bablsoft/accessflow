import { useCallback, useEffect, useMemo, useRef } from 'react';
import { useLocation, useSearchParams, type Location } from 'react-router-dom';
import {
  readListParams,
  writeListParams,
  type ListUrlSpec,
  type ListUrlValues,
} from '@/utils/listUrlParams';

export interface ListUrlState<S extends ListUrlSpec> {
  spec: S;
  values: ListUrlValues<S>;
  /** Changes the named parameters and, unless the patch sets it, returns to the first page. */
  set: (patch: Partial<ListUrlValues<S>>) => void;
  /** Drops every parameter of the list. */
  reset: () => void;
  /**
   * Identifies the history entry while the visit is fresh: its URL has no parameter of the list and
   * the list has not written to it. `null` otherwise, also after a reload or *Back* to an entry whose
   * filters the user cleared.
   */
  freshEntry: string | null;
}

/** Marks a history entry the list has written to. The browser keeps it over a reload. */
const WRITTEN = 'listStateWritten';

/** Whether a list was opened by a link with this parameter, rather than filtered on the page. */
export const isListLink = (param: string) => (location: Location) =>
  !(location.state as Record<string, unknown> | null)?.[WRITTEN] &&
  new URLSearchParams(location.search).has(param);

/**
 * Keeps a list's filters, sort and page in the URL, so a reload, back navigation and a pasted link
 * restore them (#1506). `spec` must be a constant: declare it outside the component.
 */
export function useListUrlState<S extends ListUrlSpec>(spec: S): ListUrlState<S> {
  const [searchParams, setSearchParams] = useSearchParams();
  const location = useLocation();
  const entryState = location.state as Record<string, unknown> | null;
  // React Router does not queue updates: each one starts from the last rendered URL. Two changes
  // before the next render would lose the first, so they build on this ref instead.
  const latest = useRef(searchParams);
  const latestEntryState = useRef(entryState);
  useEffect(() => {
    latest.current = searchParams;
    latestEntryState.current = entryState;
  }, [searchParams, entryState]);

  const write = useCallback(
    (next: URLSearchParams) => {
      latest.current = next;
      setSearchParams(next, {
        replace: true,
        state: { ...latestEntryState.current, [WRITTEN]: true },
      });
    },
    [setSearchParams],
  );
  const set = useCallback(
    (patch: Partial<ListUrlValues<S>>) => write(writeListParams(latest.current, spec, patch)),
    [spec, write],
  );
  const reset = useCallback(() => {
    const next = new URLSearchParams(latest.current);
    Object.keys(spec).forEach((name) => next.delete(name));
    write(next);
  }, [spec, write]);

  const values = useMemo(() => readListParams(searchParams, spec), [searchParams, spec]);
  const fresh =
    !entryState?.[WRITTEN] && !Object.keys(spec).some((name) => searchParams.has(name));
  return { spec, values, set, reset, freshEntry: fresh ? location.key : null };
}
