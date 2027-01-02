import { hashKey } from '@tanstack/react-query';
import {
  DASHBOARD_WIDGET_IDS,
  DASHBOARD_WIDGET_SIZES,
  SETUP_STEP_IDS,
  usePreferencesStore,
  type DashboardTrendsRange,
  type DashboardWidgetId,
  type PreferencesState,
  type ThemeMode,
} from '@/store/preferencesStore';
import type { ListKey } from '@/types/api';

/** The store fields that follow the user to any browser. Every other field stays in this one. */
export type SyncedPreferences = Pick<
  PreferencesState,
  | 'theme'
  | 'characterShortcuts'
  | 'sidebarCollapsed'
  | 'navExpandedSubgroups'
  | 'navPinned'
  | 'dashboardWidgets'
  | 'dashboardTrendsRange'
  | 'listColumns'
  | 'setupProgressCollapsed'
  | 'setupProgressSkipped'
>;

export type SyncState = SyncedPreferences &
  Pick<PreferencesState, 'syncOwner' | 'syncAdopted' | 'syncDirty'>;

interface SyncedKey {
  /** The key in the server's preference document. */
  key: string;
  fields: readonly (keyof SyncedPreferences)[];
  select: (state: SyncedPreferences) => unknown;
  /** The part of `fields` this key covers, when several keys share a field. */
  slice?: (state: SyncedPreferences) => unknown;
  /**
   * Whether the user never set this up. Only for a value whose default differs between releases;
   * the others are compared with today's default.
   */
  isUntouched?: (state: SyncedPreferences) => boolean;
  /**
   * The state a stored value stands for, or `null` when it does not have the expected shape. After
   * a change of shape this must still accept the old one: an older client on another device goes on
   * writing it. `state` is what the value is applied to; a key that shares its field keeps the rest.
   */
  parse: (value: unknown, state: SyncedPreferences) => Partial<SyncedPreferences> | null;
}

type JsonObject = Record<string, unknown>;

const isObject = (value: unknown): value is JsonObject =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

const isStringArray = (value: unknown): value is string[] =>
  Array.isArray(value) && value.every((item) => typeof item === 'string');

const includes = <T extends string>(allowed: readonly T[], value: unknown): value is T =>
  (allowed as readonly unknown[]).includes(value);

/** The known ids, once each. An id this version does not have (a newer or retired one) is dropped. */
const knownIds = <T extends string>(allowed: readonly T[], ids: string[]): T[] =>
  [...new Set(ids)].filter((id): id is T => includes(allowed, id));

function knownEntries<V>(
  value: JsonObject,
  isValue: (entry: unknown) => entry is V,
): Partial<Record<DashboardWidgetId, V>> {
  return Object.fromEntries(
    Object.entries(value).filter(([id, entry]) => includes(DASHBOARD_WIDGET_IDS, id) && isValue(entry)),
  ) as Partial<Record<DashboardWidgetId, V>>;
}

const isBoolean = (value: unknown): value is boolean => typeof value === 'boolean';

const THEMES: readonly ThemeMode[] = ['light', 'dark'];
const TRENDS_RANGES: readonly DashboardTrendsRange[] = ['7d', '30d', '90d'];

/**
 * One key per list, so two devices that change different lists never overwrite each other. Column
 * keys are kept as they are: only the page knows which exist.
 */
const listColumnsKey = (list: ListKey): SyncedKey => ({
  key: `lists.${list}`,
  fields: ['listColumns'],
  slice: (s) => s.listColumns[list],
  select: (s) => ({ hidden_columns: s.listColumns[list] ?? [] }),
  parse: (value, state) =>
    isObject(value) && isStringArray(value.hidden_columns)
      ? { listColumns: { ...state.listColumns, [list]: value.hidden_columns } }
      : null,
});

export const SYNCED_KEYS: readonly SyncedKey[] = [
  {
    key: 'ui.theme',
    fields: ['theme'],
    select: (s) => s.theme,
    parse: (value) => (includes(THEMES, value) ? { theme: value } : null),
  },
  {
    key: 'ui.character_shortcuts',
    fields: ['characterShortcuts'],
    select: (s) => s.characterShortcuts,
    parse: (value) => (isBoolean(value) ? { characterShortcuts: value } : null),
  },
  {
    key: 'nav.sidebar',
    fields: ['sidebarCollapsed', 'navExpandedSubgroups', 'navPinned'],
    select: (s) => ({
      collapsed: s.sidebarCollapsed,
      expanded: s.navExpandedSubgroups,
      pinned: s.navPinned,
    }),
    parse: (value) =>
      isObject(value) &&
      isBoolean(value.collapsed) &&
      isStringArray(value.expanded) &&
      isStringArray(value.pinned)
        ? {
            sidebarCollapsed: value.collapsed,
            navExpandedSubgroups: value.expanded,
            navPinned: value.pinned,
          }
        : null,
  },
  {
    key: 'dashboard.layout',
    fields: ['dashboardWidgets'],
    select: ({ dashboardWidgets: { hidden, order, collapsed, size } }) => ({
      hidden,
      order,
      collapsed,
      size,
    }),
    // The stored order is the default of the release that wrote it, which lacks every widget added
    // since: a browser nobody customised must not count as set up after an upgrade.
    isUntouched: ({ dashboardWidgets: { hidden, order, collapsed, size } }) =>
      hidden.length === 0 &&
      Object.keys(size).length === 0 &&
      !Object.values(collapsed).includes(true) &&
      sameValue(
        order,
        DASHBOARD_WIDGET_IDS.filter((id) => order.includes(id)),
      ),
    parse: (value) =>
      isObject(value) &&
      isStringArray(value.hidden) &&
      isStringArray(value.order) &&
      isObject(value.collapsed) &&
      isObject(value.size)
        ? {
            dashboardWidgets: {
              hidden: knownIds(DASHBOARD_WIDGET_IDS, value.hidden),
              order: knownIds(DASHBOARD_WIDGET_IDS, value.order),
              collapsed: knownEntries(value.collapsed, isBoolean),
              size: knownEntries(value.size, (entry) => includes(DASHBOARD_WIDGET_SIZES, entry)),
            },
          }
        : null,
  },
  {
    key: 'dashboard.trends_range',
    fields: ['dashboardTrendsRange'],
    select: (s) => s.dashboardTrendsRange,
    parse: (value) => (includes(TRENDS_RANGES, value) ? { dashboardTrendsRange: value } : null),
  },
  {
    key: 'onboarding.setup',
    fields: ['setupProgressCollapsed', 'setupProgressSkipped'],
    select: (s) => ({ collapsed: s.setupProgressCollapsed, skipped: s.setupProgressSkipped }),
    parse: (value) =>
      isObject(value) && isBoolean(value.collapsed) && isStringArray(value.skipped)
        ? {
            setupProgressCollapsed: value.collapsed,
            setupProgressSkipped: knownIds(SETUP_STEP_IDS, value.skipped),
          }
        : null,
  },
  listColumnsKey('queries'),
  listColumnsKey('audit_log'),
  listColumnsKey('reviews_queries'),
];

/** Equal as JSON, whatever the member order: the server does not keep it. */
const sameValue = (a: unknown, b: unknown): boolean => hashKey([a]) === hashKey([b]);

const sameFields = (codec: SyncedKey, a: SyncedPreferences, b: SyncedPreferences): boolean =>
  codec.slice
    ? codec.slice(a) === codec.slice(b)
    : codec.fields.every((field) => a[field] === b[field]);

const pickFields = (codec: SyncedKey, state: SyncedPreferences): Partial<SyncedPreferences> =>
  Object.fromEntries(codec.fields.map((field) => [field, state[field]]));

/** The preference keys whose fields differ between two states of the store. */
export function changedKeys(state: SyncedPreferences, previous: SyncedPreferences): string[] {
  return SYNCED_KEYS.filter((codec) => !sameFields(codec, state, previous)).map(({ key }) => key);
}

/** The `PATCH` body for the keys changed here; empty when there is nothing to send. */
export function dirtyValues(state: SyncState): Record<string, unknown> {
  return Object.fromEntries(
    SYNCED_KEYS.filter(({ key }) => state.syncDirty.includes(key)).map((codec) => [
      codec.key,
      codec.select(state),
    ]),
  );
}

/** The dirty set without `keys`, except those that changed again after `sent` was read. */
export function settleKeys(state: SyncState, sent: SyncState, keys: string[]): string[] {
  const changedSince = changedKeys(state, sent);
  return state.syncDirty.filter((key) => !keys.includes(key) || changedSince.includes(key));
}

/**
 * What changes when `userId` signs in: `null` when the preferences are already theirs. Another
 * user's synced fields go back to their initial values and nothing is left to upload. A browser
 * without an owner keeps its setup, which `reconcile` then adopts for this user. Stamping it here
 * rather than after the first read means every unsent change has a known owner, even when that read
 * never succeeds.
 */
export function claimOwner(local: SyncState, userId: string): Partial<SyncState> | null {
  if (local.syncOwner === userId) return null;
  if (local.syncOwner === null) return { syncOwner: userId, syncDirty: [...local.syncDirty] };
  const initial = usePreferencesStore.getInitialState();
  const reset = SYNCED_KEYS.map((codec) => pickFields(codec, initial));
  return Object.assign(
    { syncOwner: userId, syncAdopted: true, syncDirty: [] },
    ...reset,
  ) as Partial<SyncState>;
}

/**
 * Merges the server's document into the store, per key: a value changed here and not yet stored
 * wins, else the server's value is applied, else the local one stays. The first time, a browser
 * uploads what was set up in it and the server lacks, so a setup from before the sync is adopted
 * once. Defaults are not uploaded: stored from a new browser, they would replace the setup of an
 * older one that signs in later. (A stored theme does not say who chose it, so one taken from the
 * system setting is uploaded when that setting has changed since.)
 *
 * `keepLocal` names the keys stored after the document was requested: it may still hold their old
 * values.
 */
export function reconcile(
  local: SyncState,
  document: Record<string, unknown>,
  userId: string,
  keepLocal: readonly string[] = [],
): Partial<SyncState> {
  const claimed = claimOwner(local, userId);
  const current = { ...local, ...claimed };
  const has = (key: string) => document[key] !== undefined && document[key] !== null;

  const dirty = new Set(current.syncDirty);
  if (!current.syncAdopted) {
    const initial = usePreferencesStore.getInitialState();
    SYNCED_KEYS.filter(
      ({ key, select, isUntouched }) =>
        !has(key) &&
        !(isUntouched ? isUntouched(current) : sameValue(select(current), select(initial))),
    ).forEach(({ key }) => dirty.add(key));
  }

  // One after another: keys that share a field each build on what the one before left there.
  const applied = SYNCED_KEYS.filter(
    ({ key }) => has(key) && !dirty.has(key) && !keepLocal.includes(key),
  ).reduce<Partial<SyncedPreferences>>((changes, codec) => {
    const before = { ...current, ...changes };
    const parsed = codec.parse(document[codec.key], before);
    if (!parsed) return changes;
    // An equal value keeps the old references, so a refetch renders nothing.
    return sameValue(codec.select({ ...before, ...parsed }), codec.select(before))
      ? changes
      : { ...changes, ...parsed };
  }, {});
  return Object.assign({}, claimed, applied, {
    syncAdopted: true,
    syncDirty: [...dirty],
  }) as Partial<SyncState>;
}
