import type { TFunction } from 'i18next';
import type {
  AccessResourceKind,
  DatasourceAccessCapability,
  DatasourceAccessDenial,
  MyAccessScope,
  MyDatasourceAccessDetail,
} from '@/types/api';

/**
 * The URL contract of `/access-requests` (#1450). Every entry point builds its link with
 * `buildRequestAccessUrl` and the page reads it with `parsePrefill`, so the two cannot drift.
 * The URL carries identifiers and names only — never SQL or other free text.
 */

export const ACCESS_CAPABILITIES = ['read', 'write', 'ddl'] as const;
export type AccessCapability = (typeof ACCESS_CAPABILITIES)[number];

export const PREFILL_REASONS = ['denied', 'browse'] as const;
export type PrefillReason = (typeof PREFILL_REASONS)[number];

export interface AccessRequestPrefill {
  datasource_id?: string;
  connector_id?: string;
  capabilities?: AccessCapability[];
  schemas?: string[];
  tables?: string[];
  operations?: string[];
  reason?: PrefillReason;
}

/** The `@Size` limits of `SubmitAccessRequestBody`. */
export const MAX_SCHEMAS = 50;
export const MAX_TABLES = 200;
export const MAX_OPERATIONS = 200;

/** The durations the form offers, shortest first. */
export const ACCESS_DURATIONS = ['PT1H', 'PT4H', 'PT8H', 'P1D', 'P3D', 'P7D'] as const;
export type AccessDuration = (typeof ACCESS_DURATIONS)[number];
export const DEFAULT_ACCESS_DURATION: AccessDuration = 'PT4H';

const HOUR_MS = 3_600_000;
const DURATION_MS: Record<AccessDuration, number> = {
  PT1H: HOUR_MS,
  PT4H: 4 * HOUR_MS,
  PT8H: 8 * HOUR_MS,
  P1D: 24 * HOUR_MS,
  P3D: 72 * HOUR_MS,
  P7D: 168 * HOUR_MS,
};

function isDuration(value: string | undefined): value is AccessDuration {
  return !!value && (ACCESS_DURATIONS as readonly string[]).includes(value);
}

/**
 * The shortest offered duration that lasts at least as long as the grant being replaced and is
 * no shorter than `atLeast`. A grant with more time left than the longest option gets the longest:
 * the form cannot ask for more, and its notice says the new access may end sooner.
 */
export function durationCovering(
  expiresAt: string | undefined,
  now: number,
  atLeast: string | undefined,
): AccessDuration {
  const floor = isDuration(atLeast) ? atLeast : DEFAULT_ACCESS_DURATION;
  const remaining = expiresAt ? Date.parse(expiresAt) - now : 0;
  const needed = Math.max(DURATION_MS[floor], Number.isNaN(remaining) ? 0 : remaining);
  return ACCESS_DURATIONS.find((d) => DURATION_MS[d] >= needed) ?? 'P7D';
}

/** How many table names the justification stub spells out. */
const STUB_TABLE_NAMES = 10;

const REQUEST_ACCESS_PATH = '/access-requests';
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function isCapability(value: string): value is AccessCapability {
  return (ACCESS_CAPABILITIES as readonly string[]).includes(value);
}

function isReason(value: string): value is PrefillReason {
  return (PREFILL_REASONS as readonly string[]).includes(value);
}

function parseId(value: string | null): string | undefined {
  return value && UUID.test(value) ? value : undefined;
}

function unique(values: string[]): string[] {
  return [...new Set(values)];
}

/** Items are percent-encoded one by one, so a name may itself contain a comma. */
function parseList(value: string | null, max: number): string[] {
  if (!value) return [];
  const items: string[] = [];
  for (const raw of value.split(',')) {
    let item: string;
    try {
      item = decodeURIComponent(raw).trim();
    } catch {
      continue;
    }
    if (item) items.push(item);
  }
  return unique(items).slice(0, max);
}

function formatList(values: string[] | undefined): string | null {
  const items = unique((values ?? []).map((v) => v.trim()).filter(Boolean));
  return items.length > 0 ? items.map(encodeURIComponent).join(',') : null;
}

export function prefillResourceKind(prefill: AccessRequestPrefill): AccessResourceKind {
  return prefill.connector_id ? 'API_CONNECTOR' : 'DATASOURCE';
}

export function parsePrefill(params: URLSearchParams): AccessRequestPrefill {
  const prefill: AccessRequestPrefill = {};
  const datasourceId = parseId(params.get('datasource_id'));
  const connectorId = datasourceId ? undefined : parseId(params.get('connector_id'));
  if (datasourceId) prefill.datasource_id = datasourceId;
  if (connectorId) prefill.connector_id = connectorId;

  const capabilities = parseList(params.get('capabilities'), MAX_TABLES)
    .filter(isCapability)
    // DDL means nothing on an API connection.
    .filter((c) => !connectorId || c !== 'ddl');
  if (capabilities.length > 0) prefill.capabilities = capabilities;

  if (datasourceId) {
    const schemas = parseList(params.get('schemas'), MAX_SCHEMAS);
    const tables = parseList(params.get('tables'), MAX_TABLES);
    if (schemas.length > 0) prefill.schemas = schemas;
    if (tables.length > 0) prefill.tables = tables;
  }
  if (connectorId) {
    const operations = parseList(params.get('operations'), MAX_OPERATIONS);
    if (operations.length > 0) prefill.operations = operations;
  }

  const reason = params.get('reason');
  if (reason && isReason(reason)) prefill.reason = reason;
  return prefill;
}

export function buildRequestAccessUrl(prefill: AccessRequestPrefill = {}): string {
  const parts: string[] = [];
  const add = (key: string, value: string | null | undefined) => {
    if (value) parts.push(`${key}=${encodeURIComponent(value)}`);
  };
  add('datasource_id', prefill.datasource_id);
  add('connector_id', prefill.datasource_id ? undefined : prefill.connector_id);
  add('capabilities', formatList(prefill.capabilities));
  add('schemas', formatList(prefill.schemas));
  add('tables', formatList(prefill.tables));
  add('operations', formatList(prefill.operations));
  add('reason', prefill.reason);
  return parts.length > 0 ? `${REQUEST_ACCESS_PATH}?${parts.join('&')}` : REQUEST_ACCESS_PATH;
}

const CAPABILITY_BY_DENIAL: Record<DatasourceAccessCapability, AccessCapability> = {
  READ: 'read',
  WRITE: 'write',
  DDL: 'ddl',
};

/** The request that would cure a refused submission — built from the names the refusal echoes. */
export function prefillFromDenial(denial: DatasourceAccessDenial): AccessRequestPrefill {
  return {
    datasource_id: denial.datasource_id,
    capabilities: [CAPABILITY_BY_DENIAL[denial.capability]],
    // `*` is not a table: it marks a statement that reaches data it does not name.
    tables:
      denial.reason === 'TABLE_NOT_ALLOWED' ? denial.objects.filter((o) => o !== '*') : [],
    reason: 'denied',
  };
}

function entriesOf(scope: MyAccessScope, sourceIndex: number): string[] {
  return scope.entries
    .filter((e) => e.source_indexes.includes(sourceIndex))
    .map((e) => e.value);
}

export interface MergedPrefill {
  prefill: AccessRequestPrefill;
  /** True when the caller holds a time-boxed direct grant an approved request would replace. */
  replacesCurrent: boolean;
  /** That grant covers every table: naming a schema or table in the request would narrow it. */
  currentUnrestricted: boolean;
  /** When that grant ends. */
  currentExpiresAt?: string;
  /** The capabilities the merge added to what the prefill asked for. */
  carriedCapabilities: AccessCapability[];
}

const NOT_MERGED = { replacesCurrent: false, currentUnrestricted: false, carriedCapabilities: [] };

/**
 * An approved request *replaces* the caller's time-boxed direct grant, so the request has to carry
 * what that grant already gives or approving it would take access away.
 *
 * The response shows each allow-list as enforcement merges it, and one grant that leaves a list
 * open empties it for every grant. So a direct grant with no entry in either list is either open
 * itself or sits next to a grant that is. The two cannot be told apart, and in the first case
 * naming a table would narrow the caller from every table to a few — so the request stays open.
 */
export function mergeWithCurrentGrant(
  prefill: AccessRequestPrefill,
  detail: MyDatasourceAccessDetail | null | undefined,
): MergedPrefill {
  const index = detail
    ? detail.sources.findIndex((s) => s.kind === 'DIRECT' && !!s.expires_at)
    : -1;
  const direct = index >= 0 ? detail?.sources[index] : undefined;
  if (!detail || !direct) return { prefill, ...NOT_MERGED };

  const held: AccessCapability[] = [];
  if (direct.can_read) held.push('read');
  if (direct.can_write) held.push('write');
  if (direct.can_ddl) held.push('ddl');
  const asked = prefill.capabilities ?? [];
  const capabilities = ACCESS_CAPABILITIES.filter((c) => held.includes(c) || asked.includes(c));

  const schemas = entriesOf(detail.allowed_schemas, index);
  const tables = entriesOf(detail.allowed_tables, index);
  const unrestricted = schemas.length === 0 && tables.length === 0;

  return {
    replacesCurrent: true,
    currentUnrestricted: unrestricted,
    currentExpiresAt: direct.expires_at,
    carriedCapabilities: capabilities.filter((c) => !asked.includes(c)),
    prefill: {
      ...prefill,
      capabilities,
      schemas: unrestricted
        ? []
        : unique([...schemas, ...(prefill.schemas ?? [])]).slice(0, MAX_SCHEMAS),
      tables: unrestricted
        ? []
        : unique([...tables, ...(prefill.tables ?? [])]).slice(0, MAX_TABLES),
    },
  };
}

const CAPABILITY_LABEL_KEY = {
  read: 'access.request.can_read',
  write: 'access.request.can_write',
  ddl: 'access.request.can_ddl',
} as const satisfies Record<AccessCapability, string>;

/**
 * Starting text for the justification, written from a `t()` template and the names in the prefill.
 * It is ordinary initial text the user edits. Empty when the link gave no reason.
 */
export function justificationStub(prefill: AccessRequestPrefill, t: TFunction): string {
  if (!prefill.reason) return '';
  const capabilities = (prefill.capabilities ?? [])
    .map((c) => t(CAPABILITY_LABEL_KEY[c]))
    .join(', ');
  if (prefill.reason === 'browse' || !capabilities) return t('access.request.stub_browse');
  const tables = (prefill.tables ?? []).slice(0, STUB_TABLE_NAMES).join(', ');
  return tables
    ? t('access.request.stub_denied_tables', { capabilities, tables })
    : t('access.request.stub_denied', { capabilities });
}

/** The form fields a prefill sets; the page adds its own defaults for the rest. */
export interface PrefillFormValues {
  resource_kind: AccessResourceKind;
  datasource_id?: string;
  connector_id?: string;
  capabilities: AccessCapability[];
  allowed_schemas?: string[];
  allowed_tables?: string[];
  allowed_operations?: string[];
  requested_duration: AccessDuration;
  justification?: string;
}

function orUndefined(values: string[] | undefined): string[] | undefined {
  return values && values.length > 0 ? values : undefined;
}

/**
 * Form values for a prefill whose resource is known to be requestable. `detail` is the caller's
 * own access on the datasource, when they have any. The stub names what the link asked for, not
 * what the merge added.
 */
export function prefillFormValues(
  prefill: AccessRequestPrefill,
  detail: MyDatasourceAccessDetail | null | undefined,
  t: TFunction,
  now: number,
): PrefillFormValues {
  const result = prefill.datasource_id ? mergeWithCurrentGrant(prefill, detail) : null;
  const merged = result?.prefill ?? prefill;
  return {
    resource_kind: prefillResourceKind(prefill),
    datasource_id: prefill.datasource_id,
    connector_id: prefill.connector_id,
    capabilities: merged.capabilities?.length ? merged.capabilities : ['read'],
    allowed_schemas: orUndefined(merged.schemas),
    allowed_tables: orUndefined(merged.tables),
    allowed_operations: orUndefined(merged.operations),
    requested_duration: durationCovering(result?.currentExpiresAt, now, DEFAULT_ACCESS_DURATION),
    justification: justificationStub(prefill, t) || undefined,
  };
}
