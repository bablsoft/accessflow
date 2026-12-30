import { useCallback, useEffect, useMemo, useRef } from 'react';
import { useSearchParams } from 'react-router-dom';
import {
  readListParams,
  writeListParams,
  type ListUrlSpec,
  type ListUrlValues,
} from '@/utils/listUrlParams';

export interface ListUrlState<S extends ListUrlSpec> {
  values: ListUrlValues<S>;
  /** Changes the named parameters and, unless the patch sets it, returns to the first page. */
  set: (patch: Partial<ListUrlValues<S>>) => void;
  /** Drops every parameter of the list. */
  reset: () => void;
}

/**
 * Keeps a list's filters, sort and page in the URL, so a reload, back navigation and a pasted link
 * restore them (#1506). `spec` must be a constant: declare it outside the component.
 */
export function useListUrlState<S extends ListUrlSpec>(spec: S): ListUrlState<S> {
  const [searchParams, setSearchParams] = useSearchParams();
  // React Router does not queue updates: each one starts from the last rendered URL. Two changes
  // before the next render would lose the first, so they build on this ref instead.
  const latest = useRef(searchParams);
  useEffect(() => {
    latest.current = searchParams;
  }, [searchParams]);

  const write = useCallback(
    (next: URLSearchParams) => {
      latest.current = next;
      setSearchParams(next, { replace: true });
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
  return { values, set, reset };
}
