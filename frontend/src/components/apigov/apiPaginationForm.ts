import type {
  ApiPaginationConfig,
  ApiPaginationStrategy,
  UpdateApiConnectorInput,
} from '@/types/api';

export const MAX_PAGINATION_PAGE_SIZE = 1000;
export const MAX_PAGINATION_TEXT = 255;

/** Form model of a pagination config; no strategy means no pagination. */
export interface ApiPaginationFormValues {
  strategy?: ApiPaginationStrategy | null;
  cursor_path?: string;
  cursor_param?: string;
  offset_param?: string;
  limit_param?: string;
  page_size?: number | null;
  items_path?: string;
  max_pages?: number | null;
}

// The backend's `ApiPaginationConfigValidator.DOT_PATH`.
const DOT_PATH = /^[^.\s[\]*]+(\.[^.\s[\]*]+)*$/;

/** Dot paths only (`data.items`): a JSONPath expression would match nothing when the call runs. */
export function isDotPath(value: string): boolean {
  const path = value.trim();
  return DOT_PATH.test(path) && path !== '$' && !path.startsWith('$.');
}

const text = (value: string | undefined): string => value?.trim() ?? '';

/** The wire config, without the fields its strategy does not use; null without a strategy. */
export function toPaginationConfig(
  values: ApiPaginationFormValues | null | undefined,
): ApiPaginationConfig | null {
  if (!values?.strategy) return null;
  const itemsPath = text(values.items_path);
  const shared = {
    ...(itemsPath ? { items_path: itemsPath } : {}),
    ...(values.max_pages != null ? { max_pages: values.max_pages } : {}),
  };
  switch (values.strategy) {
    case 'CURSOR':
      return {
        strategy: 'CURSOR',
        cursor_path: text(values.cursor_path),
        cursor_param: text(values.cursor_param),
        ...shared,
      };
    case 'OFFSET':
      return {
        strategy: 'OFFSET',
        offset_param: text(values.offset_param),
        limit_param: text(values.limit_param),
        page_size: values.page_size ?? null,
        ...shared,
      };
    case 'LINK_HEADER':
      return { strategy: 'LINK_HEADER', ...shared };
  }
}

export function toPaginationFormValues(
  config: ApiPaginationConfig | null | undefined,
): ApiPaginationFormValues {
  return {
    strategy: config?.strategy ?? null,
    cursor_path: config?.cursor_path ?? undefined,
    cursor_param: config?.cursor_param ?? undefined,
    offset_param: config?.offset_param ?? undefined,
    limit_param: config?.limit_param ?? undefined,
    page_size: config?.page_size ?? null,
    items_path: config?.items_path ?? undefined,
    max_pages: config?.max_pages ?? null,
  };
}

/**
 * The connector's `pagination_defaults` for an update: nothing when unchanged, so that saving
 * another setting does not record a pagination change in the audit log, and `{}` to clear it.
 */
export function paginationDefaultsPatch(
  values: ApiPaginationFormValues | null | undefined,
  stored: ApiPaginationConfig | null | undefined,
): Pick<UpdateApiConnectorInput, 'pagination_defaults'> {
  const next = toPaginationConfig(values);
  const current = toPaginationConfig(toPaginationFormValues(stored));
  if (JSON.stringify(next) === JSON.stringify(current)) return {};
  return { pagination_defaults: next ?? {} };
}
