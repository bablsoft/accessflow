/**
 * One query parameter that a list keeps in the URL (#1506). A value the parser does not accept
 * counts as absent, so a stale or hand-edited link opens the list instead of failing the request.
 */
export interface UrlParam<T> {
  /** The value `raw` stands for, or `undefined` when it is malformed. */
  parse(raw: string): T | undefined;
  format(value: T): string;
  /** The value of an absent parameter. It is never written to the URL. */
  fallback: T;
  /** Filters only the rows already loaded, so changing it keeps the page. */
  clientSide?: boolean;
}

export type ListUrlSpec = Record<string, UrlParam<unknown>>;

export type ListUrlValues<S extends ListUrlSpec> = {
  [K in keyof S]: S[K] extends UrlParam<infer T> ? T : never;
};

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?Z$/;
const PAGE = /^\d{1,6}$/;
const CONTROL_CHARACTER = /\p{Cc}/u;
const MAX_TEXT_LENGTH = 200;

export const isUuid = (value: string): boolean => UUID.test(value);

const optional = (parse: (raw: string) => string | undefined): UrlParam<string | null> => ({
  parse,
  format: (value) => value ?? '',
  fallback: null,
});

export function enumParam<T extends string>(allowed: readonly T[]): UrlParam<T | null> {
  return {
    parse: (raw) => allowed.find((value) => value === raw),
    format: (value) => value ?? '',
    fallback: null,
  };
}

export const uuidParam = (): UrlParam<string | null> =>
  optional((raw) => (isUuid(raw) ? raw : undefined));

/** A UTC instant, normalised to the form the API parses. */
export const instantParam = (): UrlParam<string | null> =>
  optional((raw) => {
    const time = INSTANT.test(raw) ? Date.parse(raw) : NaN;
    return Number.isNaN(time) ? undefined : new Date(time).toISOString();
  });

/** `maxLength` is what the server takes, where it takes less. */
export const textParam = (maxLength = MAX_TEXT_LENGTH): UrlParam<string> => ({
  parse: (raw) => {
    const text = raw.trim();
    return text && text.length <= maxLength && !CONTROL_CHARACTER.test(text)
      ? text
      : undefined;
  },
  format: (value) => value,
  fallback: '',
});

export type CreatedSort = 'createdAt,desc' | 'createdAt,asc';

/** Newest or oldest first; newest is the default. */
export const createdSortParam = (): UrlParam<CreatedSort> => ({
  parse: (raw) => (raw === 'createdAt,desc' || raw === 'createdAt,asc' ? raw : undefined),
  format: (value) => value,
  fallback: 'createdAt,desc',
});

/** The zero-based page. Its length is capped because the server's row offset is a 32-bit number. */
export const pageParam = (): UrlParam<number> => ({
  parse: (raw) => (PAGE.test(raw) ? Number(raw) : undefined),
  format: String,
  fallback: 0,
});

/** Marks a filter that the server does not know: it narrows the page that is already loaded. */
export const clientSide = <T>(param: UrlParam<T>): UrlParam<T> => ({ ...param, clientSide: true });

export function readListParams<S extends ListUrlSpec>(
  params: URLSearchParams,
  spec: S,
): ListUrlValues<S> {
  return Object.fromEntries(
    Object.entries(spec).map(([name, param]) => {
      const raw = params.get(name);
      return [name, (raw === null ? undefined : param.parse(raw)) ?? param.fallback];
    }),
  ) as ListUrlValues<S>;
}

/**
 * `params` with `patch` applied. Defaults and unusable values are left out, and parameters the spec
 * does not name are kept. The page goes back to the first one unless the patch sets it or changes
 * only client-side filters.
 */
export function writeListParams<S extends ListUrlSpec>(
  params: URLSearchParams,
  spec: S,
  patch: Partial<ListUrlValues<S>>,
): URLSearchParams {
  const next = new URLSearchParams(params);
  const names = Object.keys(patch);
  if (!names.includes('page') && names.some((name) => !spec[name]?.clientSide)) {
    next.delete('page');
  }
  names.forEach((name) => {
    const param = spec[name];
    if (!param) return;
    const value = param.parse(param.format(patch[name]));
    if (value === undefined || value === param.fallback) next.delete(name);
    else next.set(name, param.format(value));
  });
  return next;
}
