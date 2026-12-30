import { apiClient } from './client';
import type {
  AiAnalysis,
  BreakGlassExecuteResponse,
  BreakGlassSubmitInput,
  ExecuteQueryResponse,
  GeneratedSql,
  PaginatedResponse,
  QueryDetail,
  QueryDiffResponse,
  QueryDryRunResult,
  QueryListItem,
  QueryOccurrencePage,
  QueryResultsPage,
  QueryStatus,
  QueryType,
  SubmissionReason,
  SubmitQueryResponse,
} from '@/types/api';

const BASE = '/api/v1/queries';

export interface SubmitQueryInput {
  datasource_id: string;
  sql: string;
  justification: string;
  scheduled_for?: string | null;
  submission_reason?: SubmissionReason;
  recurrence_rule?: string | null;
  recurrence_until?: string | null;
  /** The caller's own declined query that this one replaces (#1456). */
  resubmission_of?: string;
}

export interface AnalyzeQueryInput {
  datasource_id: string;
  sql: string;
}

export interface GenerateSqlInput {
  datasource_id: string;
  prompt: string;
}

export interface QueryListFilters {
  status?: QueryStatus;
  datasource_id?: string;
  submitted_by?: string;
  from?: string;
  to?: string;
  query_type?: QueryType;
  /** Exact match on the recorded calling application (#938). */
  application_name?: string;
  /** Start of the query id, or text in its SQL (#1477); the server takes at most 100 characters. */
  q?: string;
  /** Leave out the runs of recurring series; the series itself stays. */
  exclude_occurrences?: boolean;
  page?: number;
  size?: number;
}

export const queryKeys = {
  all: ['queries'] as const,
  lists: () => ['queries', 'list'] as const,
  list: (filters: QueryListFilters) => ['queries', 'list', filters] as const,
  /** `useInfiniteQuery` data has another shape than one page, so it never shares `list`'s key. */
  infiniteList: (filters: QueryListFilters) => ['queries', 'list', 'infinite', filters] as const,
  details: () => ['queries', 'detail'] as const,
  detail: (id: string) => ['queries', 'detail', id] as const,
  results: (id: string, page: number, size: number) =>
    ['queries', 'detail', id, 'results', page, size] as const,
  diff: (id: string) => ['queries', 'detail', id, 'diff'] as const,
  occurrences: (id: string, page: number, size: number) =>
    ['queries', 'detail', id, 'occurrences', page, size] as const,
};

export async function submitQuery(input: SubmitQueryInput): Promise<SubmitQueryResponse> {
  const { data } = await apiClient.post<SubmitQueryResponse>(BASE, input);
  return data;
}

export async function breakGlassSubmit(
  input: BreakGlassSubmitInput,
): Promise<BreakGlassExecuteResponse> {
  const { data } = await apiClient.post<BreakGlassExecuteResponse>(`${BASE}/break-glass`, input);
  return data;
}

export async function listQueries(
  filters: QueryListFilters = {},
): Promise<PaginatedResponse<QueryListItem>> {
  const { data } = await apiClient.get<PaginatedResponse<QueryListItem>>(BASE, {
    params: toQueryParams(filters),
  });
  return data;
}

export async function getQuery(id: string): Promise<QueryDetail> {
  const { data } = await apiClient.get<QueryDetail>(`${BASE}/${id}`);
  return data;
}

export async function cancelQuery(id: string): Promise<void> {
  await apiClient.post(`${BASE}/${id}/cancel`);
}

/** Reminds the people a review waits on (#1455); submitter only, at most once per cooldown. */
export async function nudgeQuery(id: string): Promise<void> {
  await apiClient.post(`${BASE}/${id}/nudge`);
}

export async function reanalyzeQuery(id: string): Promise<void> {
  await apiClient.post(`${BASE}/${id}/reanalyze`);
}

export async function executeQuery(id: string): Promise<ExecuteQueryResponse> {
  const { data } = await apiClient.post<ExecuteQueryResponse>(`${BASE}/${id}/execute`);
  return data;
}

export async function replayQuery(
  id: string,
  targetDatasourceId: string,
): Promise<SubmitQueryResponse> {
  const { data } = await apiClient.post<SubmitQueryResponse>(`${BASE}/${id}/replay`, null, {
    params: { targetDatasourceId },
  });
  return data;
}

export async function getQueryResults(
  id: string,
  page = 0,
  size = 100,
): Promise<QueryResultsPage> {
  const { data } = await apiClient.get<QueryResultsPage>(`${BASE}/${id}/results`, {
    params: { page, size },
  });
  return data;
}

export async function listOccurrences(
  id: string,
  page = 0,
  size = 20,
): Promise<QueryOccurrencePage> {
  const { data } = await apiClient.get<QueryOccurrencePage>(`${BASE}/${id}/occurrences`, {
    params: { page, size },
  });
  return data;
}

export async function getQueryDiff(id: string): Promise<QueryDiffResponse> {
  const { data } = await apiClient.get<QueryDiffResponse>(`${BASE}/${id}/diff`);
  return data;
}

export async function analyzeOnly(input: AnalyzeQueryInput): Promise<AiAnalysis> {
  const { data } = await apiClient.post<AiAnalysis>(`${BASE}/analyze`, input);
  return data;
}

export async function dryRunQuery(input: AnalyzeQueryInput): Promise<QueryDryRunResult> {
  const { data } = await apiClient.post<QueryDryRunResult>(`${BASE}/dry-run`, input);
  return data;
}

export async function generateSql(input: GenerateSqlInput): Promise<GeneratedSql> {
  const { data } = await apiClient.post<GeneratedSql>(`${BASE}/generate-sql`, input);
  return data;
}

export interface QueryExportResult {
  blob: Blob;
  filename: string;
  truncated: boolean;
}

export async function exportQueriesCsv(
  filters: QueryListFilters = {},
): Promise<QueryExportResult> {
  const response = await apiClient.get<Blob>(`${BASE}/export.csv`, {
    params: toQueryParams(stripPagination(filters)),
    responseType: 'blob',
  });
  const disposition = response.headers['content-disposition'];
  const filename =
    parseContentDispositionFilename(typeof disposition === 'string' ? disposition : undefined) ??
    defaultExportFilename();
  const truncatedHeader = response.headers['x-accessflow-export-truncated'];
  return {
    blob: response.data,
    filename,
    truncated: typeof truncatedHeader === 'string' && truncatedHeader.toLowerCase() === 'true',
  };
}

export const isPending = (s: QueryStatus): boolean =>
  s === 'PENDING_AI' || s === 'PENDING_REVIEW';

function toQueryParams(filters: QueryListFilters): Record<string, string | number | boolean> {
  const params: Record<string, string | number | boolean> = {};
  if (filters.status) params.status = filters.status;
  if (filters.datasource_id) params.datasource_id = filters.datasource_id;
  if (filters.submitted_by) params.submitted_by = filters.submitted_by;
  if (filters.from) params.from = filters.from;
  if (filters.to) params.to = filters.to;
  if (filters.query_type) params.query_type = filters.query_type;
  if (filters.application_name) params.application_name = filters.application_name;
  if (filters.q) params.q = filters.q;
  if (filters.exclude_occurrences) params.exclude_occurrences = true;
  if (typeof filters.page === 'number') params.page = filters.page;
  if (typeof filters.size === 'number') params.size = filters.size;
  return params;
}

function stripPagination(filters: QueryListFilters): QueryListFilters {
  const next: QueryListFilters = { ...filters };
  delete next.page;
  delete next.size;
  return next;
}

function parseContentDispositionFilename(header: string | undefined): string | null {
  if (!header) return null;
  const match = /filename="([^"]+)"/i.exec(header);
  return match?.[1] ?? null;
}

function defaultExportFilename(): string {
  const now = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  const stamp =
    `${now.getUTCFullYear()}${pad(now.getUTCMonth() + 1)}${pad(now.getUTCDate())}` +
    `-${pad(now.getUTCHours())}${pad(now.getUTCMinutes())}${pad(now.getUTCSeconds())}`;
  return `queries-${stamp}.csv`;
}
