import { keepPreviousData, useQuery, type QueryKey } from '@tanstack/react-query';
import dayjs from 'dayjs';
import { accessRequestKeys, listRequestableDatasources } from '@/api/accessRequests';
import { listUsers, userKeys } from '@/api/admin';
import { apiConnectorKeys, listApiConnectors } from '@/api/apiConnectors';
import { datasourceKeys, listDatasources } from '@/api/datasources';
import { deploymentPipelineKeys, listDeploymentPipelines } from '@/api/deploymentPipelines';
import { groupKeys, listGroups } from '@/api/groups';
import { listQueries, queryKeys } from '@/api/queries';
import { listQueryTemplates, queryTemplateKeys } from '@/api/queryTemplates';
import type { NavEntry } from '@/components/common/navModel';
import { useDebouncedValue } from '@/hooks/useDebouncedValue';
import type {
  ApiConnector,
  Datasource,
  DeploymentPipeline,
  QueryListItem,
  QueryTemplate,
  RequestableDatasource,
  User,
  UserGroup,
} from '@/types/api';

export const MIN_SEARCH_LENGTH = 2;
/** The SQL text has no index, so its search starts later and looks back a bounded time. */
const MIN_QUERY_SEARCH_LENGTH = 3;
const QUERY_SEARCH_DAYS = 90;
/** The list endpoints answer 400 to a longer `q`. */
export const MAX_SEARCH_LENGTH = 100;
export const SEARCH_DELAY_MS = 250;
const GROUP_SIZE = 5;

export interface EntityGroups {
  queries: QueryListItem[];
  datasources: Datasource[];
  templates: QueryTemplate[];
  connectors: ApiConnector[];
  pipelines: DeploymentPipeline[];
  users: User[];
  groups: UserGroup[];
  requestable: RequestableDatasource[];
}

export type EntityKind = keyof EntityGroups;

export interface EntitySearch {
  groups: EntityGroups;
  /** Results for the current text are still on their way, the pause before the request included. */
  isFetching: boolean;
  failedGroups: EntityKind[];
}

interface Source<T> {
  enabled: boolean;
  queryKey: QueryKey;
  queryFn: () => Promise<{ content: T[] }>;
  /** Whether a row found for earlier text also matches the current text. */
  stillMatches: (row: T) => boolean;
  /** The text the request was made for is no longer the text in the box. */
  outdated: boolean;
}

function useSource<T>({ enabled, queryKey, queryFn, stillMatches, outdated }: Source<T>) {
  const query = useQuery({
    queryKey,
    queryFn,
    enabled,
    staleTime: 30_000,
    placeholderData: keepPreviousData,
    // The next key press asks again; three silent retries would only delay saying so.
    retry: false,
  });
  // A disabled query still returns what it had, so its rows are dropped here. The connector list
  // ignores `size` for a user who does not manage connectors, so the limit is applied here too.
  const rows = enabled ? (query.data?.content ?? []).slice(0, GROUP_SIZE) : [];
  return {
    // Earlier rows stay, so the list does not flicker, but only those that Enter may safely open.
    rows: outdated || query.isPlaceholderData ? rows.filter(stillMatches) : rows,
    fetching: enabled && query.isFetching,
    failed: enabled && query.isError,
  };
}

/**
 * Finds entities for the command palette (#1479). Each source is the list endpoint of a page in the
 * user's menu and is asked only when that page is there; what comes back is the server's decision.
 */
export function useEntitySearch(input: string, open: boolean, entries: NavEntry[]): EntitySearch {
  const text = input.trim();
  const q = useDebouncedValue(text, SEARCH_DELAY_MS);
  const needle = text.toLowerCase();
  const contains = (...fields: (string | null | undefined)[]) =>
    fields.some((field) => field?.toLowerCase().includes(needle));

  const inNav = (...ids: string[]) => entries.some((e) => ids.includes(e.item.id));
  const longEnough = (min: number) => open && text.length >= min && q.length >= min;
  const searching = longEnough(MIN_SEARCH_LENGTH);
  const outdated = q !== text;

  const filters = { q, size: GROUP_SIZE };
  // Whole days: a time of day would make every render a new query key.
  const from = dayjs().startOf('day').subtract(QUERY_SEARCH_DAYS, 'day').toISOString();
  const queryFilters = { ...filters, from };

  const queries = useSource({
    enabled: longEnough(MIN_QUERY_SEARCH_LENGTH) && inNav('queries'),
    queryKey: queryKeys.list(queryFilters),
    queryFn: () => listQueries(queryFilters),
    // The row does not carry the SQL, so only the id can be compared.
    stillMatches: (row) => row.id.toLowerCase().startsWith(needle),
    outdated,
  });
  const datasources = useSource({
    enabled: searching && inNav('editor', 'datasources'),
    queryKey: datasourceKeys.list(filters),
    queryFn: () => listDatasources(filters),
    stillMatches: (row) => contains(row.name),
    outdated,
  });
  const templates = useSource({
    enabled: searching && inNav('editor'),
    queryKey: queryTemplateKeys.list(filters),
    queryFn: () => listQueryTemplates(filters),
    stillMatches: (row) => contains(row.name, row.description),
    outdated,
  });
  const connectors = useSource({
    enabled: searching && inNav('api-editor', 'api-connectors'),
    queryKey: apiConnectorKeys.list(filters),
    queryFn: () => listApiConnectors(filters),
    stillMatches: (row) => contains(row.name),
    outdated,
  });
  const pipelines = useSource({
    enabled: searching && inNav('deployment-pipelines'),
    queryKey: deploymentPipelineKeys.list(filters),
    queryFn: () => listDeploymentPipelines(filters),
    stillMatches: (row) => contains(row.name),
    outdated,
  });
  const users = useSource({
    enabled: searching && inNav('users'),
    queryKey: userKeys.list(filters),
    queryFn: () => listUsers(filters),
    stillMatches: (row) => contains(row.email, row.display_name),
    outdated,
  });
  const groups = useSource({
    enabled: searching && inNav('groups'),
    queryKey: groupKeys.list(filters),
    queryFn: () => listGroups(filters),
    stillMatches: (row) => contains(row.name),
    outdated,
  });

  // One unpaged list, shared with the request form and narrowed here.
  const canRequest = searching && inNav('request-access');
  const requestableQuery = useQuery({
    queryKey: accessRequestKeys.datasources(),
    queryFn: listRequestableDatasources,
    enabled: canRequest,
    retry: false,
  });
  const requestable = {
    rows: canRequest
      ? (requestableQuery.data ?? []).filter((d) => contains(d.name)).slice(0, GROUP_SIZE)
      : [],
    fetching: canRequest && requestableQuery.isFetching,
    failed: canRequest && requestableQuery.isError,
  };

  const sources = {
    queries, datasources, templates, connectors, pipelines, users, groups, requestable,
  };
  const kinds = Object.keys(sources) as EntityKind[];
  return {
    groups: {
      queries: queries.rows,
      datasources: datasources.rows,
      templates: templates.rows,
      connectors: connectors.rows,
      pipelines: pipelines.rows,
      users: users.rows,
      groups: groups.rows,
      requestable: requestable.rows,
    },
    isFetching:
      (open && outdated && text.length >= MIN_SEARCH_LENGTH) ||
      kinds.some((kind) => sources[kind].fetching),
    failedGroups: kinds.filter((kind) => sources[kind].failed),
  };
}
