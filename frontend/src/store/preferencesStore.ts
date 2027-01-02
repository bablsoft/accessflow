import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import i18n, { isSupportedLanguage, type Language } from '@/i18n';
import type { ListKey } from '@/types/api';

export type ThemeMode = 'light' | 'dark';

export const SETUP_STEP_IDS = [
  'review_plans',
  'datasources',
  'ai_provider',
  'api_connectors',
  'deployment_pipelines',
] as const;

export type SetupStepId = (typeof SETUP_STEP_IDS)[number];

/** The customizable widgets on the personalized dashboard (AF-498), in their natural order. */
export type DashboardWidgetId =
  | 'needsAttention'
  | 'pendingApprovals'
  | 'attestationsDue'
  | 'recentQueries'
  | 'myAccessRequests'
  | 'myRequestGroups'
  | 'trends'
  | 'riskMix'
  | 'activityHeatmap'
  | 'suggestions'
  | 'anomalies'
  | 'recentApiRequests'
  | 'apiRequestTrends'
  | 'pendingApiApprovals'
  | 'pendingDeploymentApprovals'
  | 'myDeployments'
  | 'deploymentVersions'
  | 'configurationHealth';

/**
 * The widget registry, in the default layout order (pairs that share a grid row sit next to each
 * other — see `DEFAULT_WIDGET_SIZE`). `DashboardPage` reconciles a user's persisted `order` with
 * this list by keeping the known ids in their stored positions and appending the rest, and
 * `hidden[]` is a deny-list, so a widget shipped after the prefs were first persisted shows up
 * without a store migration and an existing `hidden`/`order`/`size` survives untouched.
 */
export const DASHBOARD_WIDGET_IDS: DashboardWidgetId[] = [
  'needsAttention',
  'pendingApprovals',
  'recentQueries',
  'configurationHealth',
  'trends',
  'riskMix',
  'suggestions',
  'anomalies',
  'attestationsDue',
  'activityHeatmap',
  'myAccessRequests',
  'myRequestGroups',
  'pendingApiApprovals',
  'recentApiRequests',
  'pendingDeploymentApprovals',
  'myDeployments',
  'apiRequestTrends',
  'deploymentVersions',
];

/** The default order persisted by prefs v2 and earlier; only the v3 migration reads it. */
const LEGACY_WIDGET_ORDER: DashboardWidgetId[] = [
  'pendingApprovals',
  'attestationsDue',
  'recentQueries',
  'myAccessRequests',
  'myRequestGroups',
  'trends',
  'riskMix',
  'activityHeatmap',
  'suggestions',
  'anomalies',
  'recentApiRequests',
  'apiRequestTrends',
  'pendingApiApprovals',
  'pendingDeploymentApprovals',
  'myDeployments',
  'deploymentVersions',
];

/** Widget widths on the 12-track dashboard grid: a third, a half, two thirds, or the full row. */
export type DashboardWidgetSize = 'third' | 'half' | 'wide' | 'full';

/** The order the card's resize button steps through. */
export const DASHBOARD_WIDGET_SIZES: DashboardWidgetSize[] = ['third', 'half', 'wide', 'full'];

/** Grid width each widget gets until the user overrides it. */
export const DEFAULT_WIDGET_SIZE: Record<DashboardWidgetId, DashboardWidgetSize> = {
  needsAttention: 'half',
  pendingApprovals: 'half',
  recentQueries: 'half',
  trends: 'wide',
  riskMix: 'third',
  suggestions: 'half',
  anomalies: 'half',
  attestationsDue: 'wide',
  activityHeatmap: 'third',
  myAccessRequests: 'half',
  myRequestGroups: 'half',
  pendingApiApprovals: 'half',
  recentApiRequests: 'half',
  pendingDeploymentApprovals: 'half',
  myDeployments: 'half',
  apiRequestTrends: 'wide',
  deploymentVersions: 'third',
  configurationHealth: 'half',
};

export type DashboardTrendsRange = '7d' | '30d' | '90d';

export interface DashboardWidgetPreferences {
  /**
   * Widget ids the user has explicitly hidden. Anything not listed is visible, so a widget that
   * ships after the prefs were first persisted appears (and can be hidden) without a migration.
   */
  hidden: DashboardWidgetId[];
  /** Widget ids in the user's preferred order. */
  order: DashboardWidgetId[];
  /** Per-widget collapsed state. */
  collapsed: Partial<Record<DashboardWidgetId, boolean>>;
  /** Per-widget grid-span override; absent means the widget's default size. */
  size: Partial<Record<DashboardWidgetId, DashboardWidgetSize>>;
}

const defaultDashboardWidgets = (): DashboardWidgetPreferences => ({
  hidden: [],
  order: [...DASHBOARD_WIDGET_IDS],
  collapsed: {},
  size: {},
});

/** Effective grid width for a widget: the user's override, else the widget default. */
export function widgetSize(
  prefs: DashboardWidgetPreferences,
  id: DashboardWidgetId,
): DashboardWidgetSize {
  return prefs.size[id] ?? DEFAULT_WIDGET_SIZE[id];
}

/** The pre-v1 persisted widget prefs (`visible[]` allow-list instead of `hidden[]`). */
interface DashboardWidgetPreferencesV0 {
  visible?: DashboardWidgetId[];
  order?: DashboardWidgetId[];
  collapsed?: Partial<Record<DashboardWidgetId, boolean>>;
}

export interface PreferencesState {
  theme: ThemeMode;
  sidebarCollapsed: boolean;
  /**
   * Ids of sidebar sub-sections the user has expanded (AF-837). An allow-list, so every
   * sub-section — including one that ships after the prefs were first persisted — starts
   * collapsed, and a fresh login shows the nav fully closed. The key's absence from an older
   * `af-preferences` payload falls back to `[]` via zustand's shallow merge over the initial
   * state. Nothing prunes the list: an id dropped in a future nav refactor simply stops
   * matching, so a retired id lingering in a user's `af-preferences` is inert.
   */
  navExpandedSubgroups: string[];
  /** Ids of the nav destinations the user pinned to the top of the sidebar, in pin order. */
  navPinned: string[];
  /** Ids of the nav destinations visited most recently, newest first (command palette). */
  navRecent: string[];
  /**
   * Whether shortcuts of a single character (`J`, `?`, `G` then `Q`) are on. They get in the way of
   * speech input and are easy to hit by accident, so WCAG 2.1.4 asks for a way to turn them off.
   */
  characterShortcuts: boolean;
  setupProgressCollapsed: boolean;
  setupProgressSkipped: SetupStepId[];
  /** Whether the help chat drawer is open (AF-906). UI state — the transcript itself is server state. */
  helpChatOpen: boolean;
  /**
   * The help conversation the drawer is showing, or `null` before the first question of a new one.
   * Only an id: every message under it is read through TanStack Query, never mirrored here.
   */
  activeHelpSessionId: string | null;
  language: Language;
  dashboardWidgets: DashboardWidgetPreferences;
  dashboardTrendsRange: DashboardTrendsRange;
  /**
   * Keys of the columns hidden in each list (#1506). A deny-list, so a column added in a later
   * release shows up without a migration. `useColumnVisibility` applies it.
   */
  listColumns: Partial<Record<ListKey, string[]>>;
  /** Widths in px of the query editor's draggable side panels. Clamped to `EDITOR_PANEL_LIMITS`. */
  editorPanelWidths: Record<EditorPanelId, number>;
  /**
   * Bookkeeping of the server sync (`preferencesSync.ts`, `usePreferencesSync`); components never
   * read it. `syncOwner` is the id of the user the synced fields belong to, set at sign-in; `null`
   * in a browser nobody has signed in to since the sync exists. `syncAdopted` turns true once the
   * setup such a browser already had was compared with the server's document. `syncDirty` holds the
   * preference keys changed here and not yet stored by the server. All are persisted, so a change
   * made offline survives a reload.
   */
  syncOwner: string | null;
  syncAdopted: boolean;
  syncDirty: string[];
  setTheme: (t: ThemeMode) => void;
  toggleSidebar: () => void;
  toggleNavSubgroup: (id: string) => void;
  toggleNavPinned: (id: string) => void;
  recordNavVisit: (id: string) => void;
  setCharacterShortcuts: (on: boolean) => void;
  toggleSetupProgress: () => void;
  setHelpChatOpen: (open: boolean) => void;
  setActiveHelpSessionId: (id: string | null) => void;
  /** Closes the help drawer and forgets its conversation; `authStore` calls it on a user change. */
  resetHelpChat: () => void;
  skipSetupStep: (id: SetupStepId) => void;
  unskipSetupStep: (id: SetupStepId) => void;
  setLanguage: (code: string | null | undefined) => void;
  toggleWidgetVisibility: (id: DashboardWidgetId) => void;
  toggleWidgetCollapsed: (id: DashboardWidgetId) => void;
  reorderWidgets: (order: DashboardWidgetId[]) => void;
  setWidgetSize: (id: DashboardWidgetId, size: DashboardWidgetSize) => void;
  resetDashboardWidgets: () => void;
  setDashboardTrendsRange: (range: DashboardTrendsRange) => void;
  setHiddenColumns: (list: ListKey, keys: string[]) => void;
  setEditorPanelWidth: (panel: EditorPanelId, width: number) => void;
}

export type EditorPanelId = 'schema' | 'rail';

export const EDITOR_PANEL_LIMITS: Record<EditorPanelId, { min: number; max: number; initial: number }> = {
  schema: { min: 180, max: 520, initial: 240 },
  rail: { min: 280, max: 640, initial: 340 },
};

export function clampEditorPanelWidth(panel: EditorPanelId, width: number): number {
  const { min, max, initial } = EDITOR_PANEL_LIMITS[panel];
  if (!Number.isFinite(width)) return initial;
  return Math.min(max, Math.max(min, Math.round(width)));
}

export const NAV_RECENT_LIMIT = 6;

const initialTheme = (): ThemeMode => {
  if (typeof window === 'undefined') return 'light';
  return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
};

type PersistedPreferences = Record<string, unknown> & {
  dashboardWidgets?: DashboardWidgetPreferencesV0 | Partial<DashboardWidgetPreferences>;
};

/**
 * v0 → v1: `visible[]` (allow-list) becomes `hidden[]` (deny-list). Only widgets the user's
 * persisted `order` knew about can have been deliberately hidden — under v0, an id absent from
 * `order` was always shown regardless of `visible`, so it must not migrate to hidden.
 */
function migrateWidgetsToV1(state: PersistedPreferences): PersistedPreferences {
  const v0 = state.dashboardWidgets as DashboardWidgetPreferencesV0 | undefined;
  if (!v0) {
    return { ...state, dashboardWidgets: defaultDashboardWidgets() };
  }
  const visible = v0.visible ?? [...DASHBOARD_WIDGET_IDS];
  const order = v0.order ?? [...DASHBOARD_WIDGET_IDS];
  const migrated: DashboardWidgetPreferences = {
    hidden: order.filter((id) => !visible.includes(id)),
    order,
    collapsed: v0.collapsed ?? {},
    size: {},
  };
  return { ...state, dashboardWidgets: migrated };
}

/**
 * v1 → v2: the sidebar sub-section preference flips from `navCollapsedSubgroups` (a deny-list,
 * everything open until closed) to `navExpandedSubgroups` (an allow-list, everything closed
 * until opened). Nothing carries over — the nav now starts fully collapsed for everyone — and
 * the stale key is dropped so it cannot linger in `af-preferences` forever.
 */
function migrateNavSubgroupsToV2(state: PersistedPreferences): PersistedPreferences {
  const next = { ...state };
  delete next.navCollapsedSubgroups;
  return next;
}

/**
 * v2 → v3: the dashboard redesign regroups the default layout. A user who never rearranged or
 * resized anything (stored order is still the old default, no size overrides) moves to the new
 * default; any customised layout is kept exactly as it was.
 */
function migrateWidgetOrderToV3(state: PersistedPreferences): PersistedPreferences {
  const widgets = state.dashboardWidgets as Partial<DashboardWidgetPreferences> | undefined;
  if (!widgets?.order) {
    return state;
  }
  const order = widgets.order;
  const legacy = LEGACY_WIDGET_ORDER.filter((id) => order.includes(id));
  const untouched =
    Object.keys(widgets.size ?? {}).length === 0 &&
    legacy.length === order.length &&
    legacy.every((id, i) => order[i] === id);
  if (!untouched) {
    return state;
  }
  return { ...state, dashboardWidgets: { ...widgets, order: [...DASHBOARD_WIDGET_IDS] } };
}

export function migratePreferences(persisted: unknown, version: number): unknown {
  if (version >= 3 || typeof persisted !== 'object' || persisted === null) {
    return persisted;
  }
  let state = persisted as PersistedPreferences;
  if (version < 1) {
    state = migrateWidgetsToV1(state);
  }
  if (version < 2) {
    state = migrateNavSubgroupsToV2(state);
  }
  return migrateWidgetOrderToV3(state);
}

export const usePreferencesStore = create<PreferencesState>()(
  persist(
    (set, get) => ({
      theme: initialTheme(),
      sidebarCollapsed: false,
      navExpandedSubgroups: [],
      navPinned: [],
      navRecent: [],
      characterShortcuts: true,
      setupProgressCollapsed: false,
      setupProgressSkipped: [],
      helpChatOpen: false,
      activeHelpSessionId: null,
      language: 'en',
      dashboardWidgets: defaultDashboardWidgets(),
      dashboardTrendsRange: '30d',
      listColumns: {},
      editorPanelWidths: {
        schema: EDITOR_PANEL_LIMITS.schema.initial,
        rail: EDITOR_PANEL_LIMITS.rail.initial,
      },
      syncOwner: null,
      syncAdopted: false,
      syncDirty: [],
      setTheme: (theme) => set({ theme }),
      toggleSidebar: () =>
        set((s) => ({ sidebarCollapsed: !s.sidebarCollapsed })),
      toggleNavPinned: (id) =>
        set((s) => ({
          navPinned: s.navPinned.includes(id)
            ? s.navPinned.filter((x) => x !== id)
            : [...s.navPinned, id],
        })),
      recordNavVisit: (id) =>
        set((s) =>
          s.navRecent[0] === id
            ? s
            : { navRecent: [id, ...s.navRecent.filter((x) => x !== id)].slice(0, NAV_RECENT_LIMIT) },
        ),
      toggleNavSubgroup: (id) =>
        set((s) => ({
          navExpandedSubgroups: s.navExpandedSubgroups.includes(id)
            ? s.navExpandedSubgroups.filter((x) => x !== id)
            : [...s.navExpandedSubgroups, id],
        })),
      setCharacterShortcuts: (characterShortcuts) => set({ characterShortcuts }),
      toggleSetupProgress: () =>
        set((s) => ({ setupProgressCollapsed: !s.setupProgressCollapsed })),
      setHelpChatOpen: (helpChatOpen) => set({ helpChatOpen }),
      setActiveHelpSessionId: (activeHelpSessionId) => set({ activeHelpSessionId }),
      resetHelpChat: () => set({ helpChatOpen: false, activeHelpSessionId: null }),
      skipSetupStep: (id) =>
        set((s) => (s.setupProgressSkipped.includes(id)
          ? s
          : { setupProgressSkipped: [...s.setupProgressSkipped, id] })),
      unskipSetupStep: (id) =>
        set((s) => ({
          setupProgressSkipped: s.setupProgressSkipped.filter((x) => x !== id),
        })),
      setLanguage: (code) => {
        const next: Language = isSupportedLanguage(code) ? code : 'en';
        if (next === get().language) {
          return;
        }
        set({ language: next });
        if (i18n.language !== next) {
          void i18n.changeLanguage(next);
        }
      },
      toggleWidgetVisibility: (id) =>
        set((s) => {
          const hidden = s.dashboardWidgets.hidden.includes(id)
            ? s.dashboardWidgets.hidden.filter((w) => w !== id)
            : [...s.dashboardWidgets.hidden, id];
          return { dashboardWidgets: { ...s.dashboardWidgets, hidden } };
        }),
      toggleWidgetCollapsed: (id) =>
        set((s) => ({
          dashboardWidgets: {
            ...s.dashboardWidgets,
            collapsed: {
              ...s.dashboardWidgets.collapsed,
              [id]: !s.dashboardWidgets.collapsed[id],
            },
          },
        })),
      reorderWidgets: (order) =>
        set((s) => ({ dashboardWidgets: { ...s.dashboardWidgets, order } })),
      setWidgetSize: (id, size) =>
        set((s) => ({
          dashboardWidgets: {
            ...s.dashboardWidgets,
            size: { ...s.dashboardWidgets.size, [id]: size },
          },
        })),
      resetDashboardWidgets: () => set({ dashboardWidgets: defaultDashboardWidgets() }),
      setDashboardTrendsRange: (range) => set({ dashboardTrendsRange: range }),
      setHiddenColumns: (list, keys) =>
        set((s) => ({ listColumns: { ...s.listColumns, [list]: keys } })),
      setEditorPanelWidth: (panel, width) =>
        set((s) => ({
          editorPanelWidths: {
            ...s.editorPanelWidths,
            [panel]: clampEditorPanelWidth(panel, width),
          },
        })),
    }),
    {
      name: 'af-preferences',
      version: 3,
      // Everything but the help chat's two keys. `activeHelpSessionId` names a conversation that
      // belongs to one signed-in user, and `logout` does not clear `af-preferences` — persisting
      // it would hand the next person on this browser a 404 on someone else's transcript, and
      // reopen a drawer they never opened. Both are per-visit state, so neither is stored, and
      // `resetHelpChat` drops them from memory when the signed-in user changes.
      partialize: ({
        helpChatOpen: _helpChatOpen,
        activeHelpSessionId: _activeHelpSessionId,
        ...persisted
      }) => persisted,
      // The persisted payload is a plain partial snapshot; migratePreferences is typed `unknown`
      // so tests can feed raw JSON. zustand merges it over the initial state after this cast.
      migrate: (persisted, version) => migratePreferences(persisted, version) as PreferencesState,
    },
  ),
);
