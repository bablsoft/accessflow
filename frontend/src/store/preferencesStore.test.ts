import { beforeEach, describe, expect, it } from 'vitest';
import {
  DASHBOARD_WIDGET_IDS,
  DEFAULT_WIDGET_SIZE,
  EDITOR_PANEL_LIMITS,
  clampEditorPanelWidth,
  migratePreferences,
  usePreferencesStore,
  widgetSize,
  type DashboardWidgetPreferences,
} from './preferencesStore';

function reset() {
  usePreferencesStore.setState({
    theme: 'light',
    sidebarCollapsed: false,
    navExpandedSubgroups: [],
    setupProgressCollapsed: false,
    setupProgressSkipped: [],
    language: 'en',
    dashboardWidgets: {
      hidden: [],
      order: [...DASHBOARD_WIDGET_IDS],
      collapsed: {},
      size: {},
    },
    dashboardTrendsRange: '30d',
    editorPanelWidths: { schema: 240, rail: 340 },
  });
}

describe('preferencesStore base actions', () => {
  beforeEach(reset);

  it('setTheme updates the theme', () => {
    usePreferencesStore.getState().setTheme('dark');
    expect(usePreferencesStore.getState().theme).toBe('dark');
  });

  it('setEditorPanelWidth stores one panel, rounded and clamped to its limits', () => {
    const { setEditorPanelWidth } = usePreferencesStore.getState();
    setEditorPanelWidth('schema', 312.6);
    expect(usePreferencesStore.getState().editorPanelWidths).toEqual({ schema: 313, rail: 340 });
    setEditorPanelWidth('rail', 9_999);
    setEditorPanelWidth('schema', 1);
    expect(usePreferencesStore.getState().editorPanelWidths).toEqual({
      schema: EDITOR_PANEL_LIMITS.schema.min,
      rail: EDITOR_PANEL_LIMITS.rail.max,
    });
  });

  it('clampEditorPanelWidth falls back to the initial width for a non-number', () => {
    expect(clampEditorPanelWidth('rail', Number.NaN)).toBe(EDITOR_PANEL_LIMITS.rail.initial);
  });

  it('toggleNavSubgroup adds then removes a sidebar sub-section id (AF-837)', () => {
    usePreferencesStore.getState().toggleNavSubgroup('security-identity');
    expect(usePreferencesStore.getState().navExpandedSubgroups).toEqual(['security-identity']);
    usePreferencesStore.getState().toggleNavSubgroup('workflow-api');
    expect(usePreferencesStore.getState().navExpandedSubgroups)
      .toEqual(['security-identity', 'workflow-api']);
    usePreferencesStore.getState().toggleNavSubgroup('security-identity');
    expect(usePreferencesStore.getState().navExpandedSubgroups).toEqual(['workflow-api']);
  });

  it('starts with every sidebar sub-section collapsed', () => {
    expect(usePreferencesStore.getState().navExpandedSubgroups).toEqual([]);
  });

  it('toggleSidebar flips collapsed state', () => {
    usePreferencesStore.getState().toggleSidebar();
    expect(usePreferencesStore.getState().sidebarCollapsed).toBe(true);
    usePreferencesStore.getState().toggleSidebar();
    expect(usePreferencesStore.getState().sidebarCollapsed).toBe(false);
  });

  it('toggleSetupProgress flips collapsed state', () => {
    usePreferencesStore.getState().toggleSetupProgress();
    expect(usePreferencesStore.getState().setupProgressCollapsed).toBe(true);
  });

  it('skipSetupStep adds once and unskip removes', () => {
    usePreferencesStore.getState().skipSetupStep('datasources');
    usePreferencesStore.getState().skipSetupStep('datasources'); // idempotent
    expect(usePreferencesStore.getState().setupProgressSkipped).toEqual(['datasources']);
    usePreferencesStore.getState().unskipSetupStep('datasources');
    expect(usePreferencesStore.getState().setupProgressSkipped).toEqual([]);
  });

  it('setLanguage accepts a supported code and falls back for unsupported', () => {
    usePreferencesStore.getState().setLanguage('de');
    expect(usePreferencesStore.getState().language).toBe('de');
    usePreferencesStore.getState().setLanguage('xx');
    expect(usePreferencesStore.getState().language).toBe('en');
  });

  it('setLanguage is a no-op when unchanged', () => {
    usePreferencesStore.getState().setLanguage('en');
    expect(usePreferencesStore.getState().language).toBe('en');
  });
});

describe('preferencesStore dashboard widgets', () => {
  beforeEach(reset);

  it('defaults to nothing hidden, natural order, no size overrides', () => {
    const { dashboardWidgets, dashboardTrendsRange } = usePreferencesStore.getState();
    expect(dashboardWidgets.hidden).toEqual([]);
    expect(dashboardWidgets.order).toEqual(DASHBOARD_WIDGET_IDS);
    expect(dashboardWidgets.collapsed).toEqual({});
    expect(dashboardWidgets.size).toEqual({});
    expect(dashboardTrendsRange).toBe('30d');
  });

  it('puts "Needs your attention" first, at half width, in a fresh layout (#1459)', () => {
    usePreferencesStore.getState().resetDashboardWidgets();
    const { dashboardWidgets } = usePreferencesStore.getState();
    expect(dashboardWidgets.order[0]).toBe('needsAttention');
    expect(widgetSize(dashboardWidgets, 'needsAttention')).toBe('half');
  });

  it('toggleWidgetVisibility hides then re-shows a widget', () => {
    usePreferencesStore.getState().toggleWidgetVisibility('trends');
    expect(usePreferencesStore.getState().dashboardWidgets.hidden).toContain('trends');
    usePreferencesStore.getState().toggleWidgetVisibility('trends');
    expect(usePreferencesStore.getState().dashboardWidgets.hidden).not.toContain('trends');
  });

  it('toggleWidgetCollapsed flips per-widget collapsed state', () => {
    usePreferencesStore.getState().toggleWidgetCollapsed('suggestions');
    expect(usePreferencesStore.getState().dashboardWidgets.collapsed.suggestions).toBe(true);
    usePreferencesStore.getState().toggleWidgetCollapsed('suggestions');
    expect(usePreferencesStore.getState().dashboardWidgets.collapsed.suggestions).toBe(false);
  });

  it('reorderWidgets replaces the order', () => {
    const reversed = [...DASHBOARD_WIDGET_IDS].reverse();
    usePreferencesStore.getState().reorderWidgets(reversed);
    expect(usePreferencesStore.getState().dashboardWidgets.order).toEqual(reversed);
  });

  it('setWidgetSize overrides the default and widgetSize resolves it', () => {
    const before = usePreferencesStore.getState().dashboardWidgets;
    expect(widgetSize(before, 'trends')).toBe(DEFAULT_WIDGET_SIZE.trends);
    usePreferencesStore.getState().setWidgetSize('trends', 'full');
    const after = usePreferencesStore.getState().dashboardWidgets;
    expect(after.size.trends).toBe('full');
    expect(widgetSize(after, 'trends')).toBe('full');
  });

  it('resetDashboardWidgets restores the defaults', () => {
    usePreferencesStore.getState().toggleWidgetVisibility('anomalies');
    usePreferencesStore.getState().toggleWidgetCollapsed('trends');
    usePreferencesStore.getState().setWidgetSize('recentQueries', 'full');
    usePreferencesStore.getState().reorderWidgets([...DASHBOARD_WIDGET_IDS].reverse());
    usePreferencesStore.getState().resetDashboardWidgets();
    const { dashboardWidgets } = usePreferencesStore.getState();
    expect(dashboardWidgets).toEqual({
      hidden: [],
      order: DASHBOARD_WIDGET_IDS,
      collapsed: {},
      size: {},
    });
  });

  it('setDashboardTrendsRange persists the range preference', () => {
    usePreferencesStore.getState().setDashboardTrendsRange('7d');
    expect(usePreferencesStore.getState().dashboardTrendsRange).toBe('7d');
  });

  it('keeps other widget prefs intact when toggling one', () => {
    usePreferencesStore.getState().toggleWidgetCollapsed('anomalies');
    usePreferencesStore.getState().toggleWidgetVisibility('pendingApprovals');
    const { dashboardWidgets } = usePreferencesStore.getState();
    expect(dashboardWidgets.collapsed.anomalies).toBe(true);
    expect(dashboardWidgets.hidden).toContain('pendingApprovals');
    expect(dashboardWidgets.hidden).not.toContain('anomalies');
  });
});

describe('migratePreferences', () => {
  it('turns the visible allow-list into a hidden deny-list', () => {
    const migrated = migratePreferences(
      {
        theme: 'dark',
        dashboardWidgets: {
          visible: ['recentQueries', 'trends'],
          order: ['recentQueries', 'trends', 'suggestions', 'anomalies'],
          collapsed: { trends: true },
        },
      },
      0,
    ) as { theme: string; dashboardWidgets: DashboardWidgetPreferences };
    expect(migrated.dashboardWidgets.hidden).toEqual(['suggestions', 'anomalies']);
    // The stored order was still the old default, so the v3 step moves it to the new one.
    expect(migrated.dashboardWidgets.order).toEqual(DASHBOARD_WIDGET_IDS);
    expect(migrated.dashboardWidgets.collapsed).toEqual({ trends: true });
    expect(migrated.dashboardWidgets.size).toEqual({});
    expect(migrated.theme).toBe('dark');
  });

  it('does not hide a widget absent from the persisted order (the v0 visibility bug)', () => {
    // Under v0, a widget missing from `order` was always shown regardless of `visible` — so its
    // absence from `visible` is not evidence the user hid it.
    const migrated = migratePreferences(
      {
        dashboardWidgets: {
          visible: ['recentQueries'],
          order: ['recentQueries', 'trends'],
          collapsed: {},
        },
      },
      0,
    ) as { dashboardWidgets: DashboardWidgetPreferences };
    expect(migrated.dashboardWidgets.hidden).toEqual(['trends']);
    expect(migrated.dashboardWidgets.hidden).not.toContain('suggestions');
  });

  it('falls back to defaults when dashboardWidgets is missing', () => {
    const migrated = migratePreferences({ theme: 'light' }, 0) as {
      dashboardWidgets: DashboardWidgetPreferences;
    };
    expect(migrated.dashboardWidgets.hidden).toEqual([]);
    expect(migrated.dashboardWidgets.order).toEqual(DASHBOARD_WIDGET_IDS);
  });

  it('tolerates a partially-missing v0 payload', () => {
    const migrated = migratePreferences({ dashboardWidgets: {} }, 0) as {
      dashboardWidgets: DashboardWidgetPreferences;
    };
    expect(migrated.dashboardWidgets.hidden).toEqual([]);
    expect(migrated.dashboardWidgets.order).toEqual(DASHBOARD_WIDGET_IDS);
    expect(migrated.dashboardWidgets.size).toEqual({});
  });

  it('v1 → v2 drops the retired navCollapsedSubgroups deny-list', () => {
    // The deny-list is not inverted into the allow-list: the nav now starts fully collapsed for
    // everyone, so a user who had left three sections open gets them closed on the next load.
    const v1 = {
      theme: 'dark',
      sidebarCollapsed: true,
      navCollapsedSubgroups: ['security-identity'],
    };
    const migrated = migratePreferences(v1, 1) as Record<string, unknown>;
    expect(migrated).not.toBe(v1);
    expect(migrated.navCollapsedSubgroups).toBeUndefined();
    expect(migrated.theme).toBe('dark');

    // The new key is absent too, and zustand's shallow merge over the initial state supplies `[]`.
    // This pins that — a `partialize`/custom `merge` turning it into `undefined` would make
    // Sidebar's `.includes()` throw on the first render.
    expect(migrated.navExpandedSubgroups).toBeUndefined();
    const hydrated = { ...usePreferencesStore.getState(), ...migrated };
    expect(hydrated.navExpandedSubgroups).toEqual([]);
  });

  it('carries a v0 payload through both steps', () => {
    const v0 = {
      navCollapsedSubgroups: ['workflow-api'],
      dashboardWidgets: { visible: ['trends'], order: ['trends', 'riskMix'] },
    };
    const migrated = migratePreferences(v0, 0) as {
      navCollapsedSubgroups?: unknown;
      dashboardWidgets: DashboardWidgetPreferences;
    };
    expect(migrated.navCollapsedSubgroups).toBeUndefined();
    expect(migrated.dashboardWidgets.hidden).toEqual(['riskMix']);
  });

  it('passes v3 state and non-object payloads through unchanged', () => {
    const v3 = { dashboardWidgets: { hidden: [], order: [], collapsed: {}, size: {} } };
    expect(migratePreferences(v3, 3)).toBe(v3);
    // A layout stored before a widget shipped stays as it is; DashboardPage appends the new widget.
    const older = {
      dashboardWidgets: {
        hidden: ['trends'],
        order: DASHBOARD_WIDGET_IDS.filter((id) => id !== 'needsAttention'),
        collapsed: { riskMix: true },
        size: { trends: 'full' },
      },
    };
    expect(migratePreferences(older, 3)).toBe(older);
    expect(migratePreferences(null, 0)).toBeNull();
  });

  const LEGACY_ORDER = [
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

  it('v2 → v3 moves an untouched layout to the regrouped default, keeping hidden and collapsed', () => {
    const migrated = migratePreferences(
      {
        dashboardWidgets: {
          hidden: ['anomalies'],
          order: LEGACY_ORDER,
          collapsed: { trends: true },
          size: {},
        },
      },
      2,
    ) as { dashboardWidgets: DashboardWidgetPreferences };
    expect(migrated.dashboardWidgets.order).toEqual(DASHBOARD_WIDGET_IDS);
    expect(migrated.dashboardWidgets.hidden).toEqual(['anomalies']);
    expect(migrated.dashboardWidgets.collapsed).toEqual({ trends: true });
  });

  it('v2 → v3 also recognises an older, shorter default order', () => {
    const migrated = migratePreferences(
      { dashboardWidgets: { hidden: [], order: LEGACY_ORDER.slice(0, 10), collapsed: {}, size: {} } },
      2,
    ) as { dashboardWidgets: DashboardWidgetPreferences };
    expect(migrated.dashboardWidgets.order).toEqual(DASHBOARD_WIDGET_IDS);
  });

  it('v2 → v3 keeps a reordered layout exactly as the user left it', () => {
    const order = ['trends', ...LEGACY_ORDER.filter((id) => id !== 'trends')];
    const state = { dashboardWidgets: { hidden: [], order, collapsed: {}, size: {} } };
    expect(migratePreferences(state, 2)).toBe(state);
  });

  it('v2 → v3 keeps the order of a layout with a resized widget', () => {
    const state = {
      dashboardWidgets: { hidden: [], order: LEGACY_ORDER, collapsed: {}, size: { trends: 'full' } },
    };
    expect(migratePreferences(state, 2)).toBe(state);
  });

  it('v2 → v3 tolerates a payload with no widget prefs', () => {
    const state = { theme: 'dark' };
    expect(migratePreferences(state, 2)).toBe(state);
  });
});

describe('nav pins and recents', () => {
  beforeEach(() => {
    usePreferencesStore.setState({ navPinned: [], navRecent: [] });
  });

  it('toggles a pinned destination, keeping pin order', () => {
    const { toggleNavPinned } = usePreferencesStore.getState();
    toggleNavPinned('users');
    toggleNavPinned('audit');
    expect(usePreferencesStore.getState().navPinned).toEqual(['users', 'audit']);
    toggleNavPinned('users');
    expect(usePreferencesStore.getState().navPinned).toEqual(['audit']);
  });

  it('keeps recents newest-first, de-duplicated and capped', () => {
    const { recordNavVisit } = usePreferencesStore.getState();
    ['a', 'b', 'a', 'c', 'd', 'e', 'f', 'g'].forEach(recordNavVisit);
    const recent = usePreferencesStore.getState().navRecent;
    expect(recent).toEqual(['g', 'f', 'e', 'd', 'c', 'a']);
    recordNavVisit('g');
    expect(usePreferencesStore.getState().navRecent).toBe(recent);
  });
});
