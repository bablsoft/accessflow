import { describe, expect, it } from 'vitest';
import { DASHBOARD_WIDGET_IDS, usePreferencesStore } from './preferencesStore';
import {
  SYNCED_KEYS,
  changedKeys,
  claimOwner,
  dirtyValues,
  reconcile,
  settleKeys,
  type SyncState,
} from './preferencesSync';

const ALL_KEYS = [
  'ui.theme',
  'ui.character_shortcuts',
  'nav.sidebar',
  'dashboard.layout',
  'dashboard.trends_range',
  'onboarding.setup',
  'lists.queries',
  'lists.audit_log',
  'lists.reviews_queries',
];

/** A setup that differs from the defaults in every synced field. */
const customised: SyncState = {
  theme: 'dark',
  characterShortcuts: false,
  sidebarCollapsed: true,
  navExpandedSubgroups: ['workflow-api'],
  navPinned: ['audit'],
  dashboardWidgets: {
    hidden: ['trends'],
    order: ['riskMix', 'trends'],
    collapsed: { anomalies: true },
    size: { riskMix: 'full' },
  },
  dashboardTrendsRange: '90d',
  setupProgressCollapsed: true,
  setupProgressSkipped: ['ai_provider'],
  listColumns: { queries: ['risk'], audit_log: ['ip_address'], reviews_queries: ['fromTheFuture'] },
  syncOwner: 'u-1',
  syncAdopted: true,
  syncDirty: [],
};

const customisedDocument = {
  'ui.theme': 'dark',
  'ui.character_shortcuts': false,
  'nav.sidebar': { collapsed: true, expanded: ['workflow-api'], pinned: ['audit'] },
  'dashboard.layout': {
    hidden: ['trends'],
    order: ['riskMix', 'trends'],
    collapsed: { anomalies: true },
    size: { riskMix: 'full' },
  },
  'dashboard.trends_range': '90d',
  'onboarding.setup': { collapsed: true, skipped: ['ai_provider'] },
  'lists.queries': { hidden_columns: ['risk'] },
  'lists.audit_log': { hidden_columns: ['ip_address'] },
  'lists.reviews_queries': { hidden_columns: ['fromTheFuture'] },
};

const defaults = (overrides: Partial<SyncState> = {}): SyncState => ({
  ...usePreferencesStore.getInitialState(),
  theme: 'light',
  syncOwner: 'u-1',
  syncAdopted: true,
  syncDirty: [],
  ...overrides,
});

const codec = (key: string) => {
  const found = SYNCED_KEYS.find((candidate) => candidate.key === key);
  if (!found) throw new Error(`no codec for ${key}`);
  return found;
};

const syncedFields = ({ syncOwner: _owner, syncDirty: _dirty, ...fields }: SyncState) => fields;

describe('SYNCED_KEYS', () => {
  it('covers exactly the nine keys of the contract', () => {
    expect(SYNCED_KEYS.map(({ key }) => key)).toEqual(ALL_KEYS);
  });

  it.each(Object.entries(customisedDocument))('%s survives a round trip', (key, wire) => {
    const { select, parse, fields } = codec(key);
    expect(select(customised)).toEqual(wire);
    const parsed = parse(JSON.parse(JSON.stringify(wire)), defaults());
    expect(Object.keys(parsed ?? {}).sort()).toEqual([...fields].sort());
    expect(select({ ...defaults(), ...parsed })).toEqual(wire);
  });

  it.each([
    ['ui.theme', 'blue'],
    ['ui.theme', { theme: 'dark' }],
    ['ui.character_shortcuts', 'off'],
    ['ui.character_shortcuts', { on: true }],
    ['nav.sidebar', null],
    ['nav.sidebar', true],
    ['nav.sidebar', []],
    ['nav.sidebar', { collapsed: 'yes', expanded: [], pinned: [] }],
    ['nav.sidebar', { collapsed: true, expanded: 'workflow-api', pinned: [] }],
    ['nav.sidebar', { collapsed: true, expanded: [], pinned: [1] }],
    ['dashboard.layout', 'default'],
    ['dashboard.layout', { hidden: {}, order: [], collapsed: {}, size: {} }],
    ['dashboard.layout', { hidden: [], order: [null], collapsed: {}, size: {} }],
    ['dashboard.layout', { hidden: [], order: [], collapsed: [], size: {} }],
    ['dashboard.layout', { hidden: [], order: [], collapsed: {} }],
    ['dashboard.trends_range', '365d'],
    ['dashboard.trends_range', 30],
    ['onboarding.setup', []],
    ['onboarding.setup', { collapsed: 1, skipped: [] }],
    ['onboarding.setup', { collapsed: true, skipped: 'all' }],
    ['lists.queries', ['risk']],
    ['lists.queries', {}],
    ['lists.audit_log', { hidden_columns: 'ip_address' }],
    ['lists.reviews_queries', { hidden_columns: [1] }],
  ])('%s ignores the malformed value %j', (key, value) => {
    expect(codec(key).parse(value, defaults())).toBeNull();
  });

  it('drops the ids and entries this version does not know, and repeated ids', () => {
    expect(
      codec('dashboard.layout').parse({
        hidden: ['trends', 'fromTheFuture'],
        order: ['trends', 'fromTheFuture', 'riskMix', 'trends'],
        collapsed: { trends: true, riskMix: 'yes', fromTheFuture: true },
        size: { trends: 'full', riskMix: 'gigantic', fromTheFuture: 'half' },
      }, defaults()),
    ).toEqual({
      dashboardWidgets: {
        hidden: ['trends'],
        order: ['trends', 'riskMix'],
        collapsed: { trends: true },
        size: { trends: 'full' },
      },
    });
    expect(
      codec('onboarding.setup').parse(
        { collapsed: false, skipped: ['datasources', 'gone'] },
        defaults(),
      ),
    ).toEqual({ setupProgressCollapsed: false, setupProgressSkipped: ['datasources'] });
  });
});

describe('changedKeys, dirtyValues and settleKeys', () => {
  it('names the key of each changed field once', () => {
    const before = defaults();
    expect(changedKeys(before, before)).toEqual([]);
    expect(
      changedKeys({ ...before, sidebarCollapsed: true, navPinned: ['audit'], theme: 'dark' }, before),
    ).toEqual(['ui.theme', 'nav.sidebar']);
  });

  it('names only the list whose columns changed', () => {
    const before = defaults({ listColumns: { queries: ['risk'] } });
    const after = { ...before, listColumns: { ...before.listColumns, audit_log: ['ip_address'] } };
    expect(changedKeys(after, before)).toEqual(['lists.audit_log']);
    expect(dirtyValues({ ...after, syncDirty: ['lists.audit_log'] })).toEqual({
      'lists.audit_log': { hidden_columns: ['ip_address'] },
    });
  });

  it('sends the dirty keys only, and none it does not know', () => {
    expect(
      dirtyValues({ ...customised, syncDirty: ['nav.sidebar', 'lists.fromTheFuture'] }),
    ).toEqual({ 'nav.sidebar': customisedDocument['nav.sidebar'] });
    expect(dirtyValues(customised)).toEqual({});
  });

  it('keeps a key dirty when it changed again after it was sent', () => {
    const sent = defaults({ syncDirty: ['ui.theme', 'nav.sidebar'] });
    const now = { ...sent, theme: 'dark' as const };
    expect(settleKeys(now, sent, ['ui.theme', 'nav.sidebar'])).toEqual(['ui.theme']);
    expect(settleKeys(sent, sent, ['ui.theme'])).toEqual(['nav.sidebar']);
  });
});

/** A browser nobody has signed in to since the sync exists. */
const unstamped = { syncOwner: null, syncAdopted: false };

describe('claimOwner', () => {
  it('resets the synced fields and forgets the unsent changes of another user', () => {
    const claimed = claimOwner({ ...customised, syncDirty: ['ui.theme'] }, 'u-2');
    const initial = usePreferencesStore.getInitialState();
    expect(claimed).toMatchObject({
      syncOwner: 'u-2',
      syncAdopted: true,
      syncDirty: [],
      theme: initial.theme,
      sidebarCollapsed: false,
      navExpandedSubgroups: [],
      navPinned: [],
      dashboardTrendsRange: '30d',
      setupProgressCollapsed: false,
      setupProgressSkipped: [],
      listColumns: {},
    });
    expect(claimed?.dashboardWidgets?.order).toEqual(DASHBOARD_WIDGET_IDS);
    expect(claimed).not.toHaveProperty('language');
  });

  it('has nothing to do for the same user', () => {
    expect(claimOwner(customised, 'u-1')).toBeNull();
  });

  it('stamps a browser without an owner and leaves its setup to be adopted', () => {
    expect(claimOwner({ ...customised, ...unstamped }, 'u-1')).toEqual({
      syncOwner: 'u-1',
      syncDirty: [],
    });
  });

  it('does not pass on what one user changed before their first read succeeded', () => {
    const first = { ...defaults(unstamped), ...claimOwner(defaults(unstamped), 'u-1') };
    const changed: SyncState = { ...first, navPinned: ['audit'], syncDirty: ['nav.sidebar'] };
    const second = { ...changed, ...claimOwner(changed, 'u-2') };
    expect(second).toMatchObject({ syncOwner: 'u-2', navPinned: [], syncDirty: [] });
    const patch = reconcile(second, { 'nav.sidebar': customisedDocument['nav.sidebar'] }, 'u-2');
    expect(patch.syncDirty).toEqual([]);
  });
});

describe('reconcile', () => {
  it('applies the server values for the same user', () => {
    const merged = { ...defaults(), ...reconcile(defaults(), customisedDocument, 'u-1') };
    expect(syncedFields(merged)).toMatchObject(syncedFields(customised));
    expect(merged.syncDirty).toEqual([]);
  });

  it('keeps an unsent local change and applies the rest', () => {
    const local = defaults({ syncDirty: ['ui.theme'] });
    const patch = reconcile(local, customisedDocument, 'u-1');
    expect(patch).not.toHaveProperty('theme');
    expect(patch.sidebarCollapsed).toBe(true);
    expect(patch.syncDirty).toEqual(['ui.theme']);
  });

  it('applies one list without touching the others, sent or not', () => {
    const local = defaults({
      listColumns: { queries: ['risk'], audit_log: ['actor'] },
      syncDirty: ['lists.queries'],
    });
    const patch = reconcile(
      local,
      {
        'lists.queries': { hidden_columns: ['status'] },
        'lists.reviews_queries': { hidden_columns: ['progress'] },
      },
      'u-1',
    );
    expect(patch).toEqual({
      listColumns: { queries: ['risk'], audit_log: ['actor'], reviews_queries: ['progress'] },
      syncAdopted: true,
      syncDirty: ['lists.queries'],
    });
  });

  it('keeps the local value, without uploading it, when the server has none', () => {
    const patch = reconcile(customised, { 'ui.theme': null }, 'u-1');
    expect(patch).toEqual({ syncAdopted: true, syncDirty: [] });
  });

  it('keeps the local value when the stored one is malformed', () => {
    const patch = reconcile(customised, { 'ui.theme': 'blue' }, 'u-1');
    expect(patch).toEqual({ syncAdopted: true, syncDirty: [] });
  });

  it('changes nothing when only the member order differs', () => {
    const patch = reconcile(
      customised,
      { 'nav.sidebar': { pinned: ['audit'], expanded: ['workflow-api'], collapsed: true } },
      'u-1',
    );
    expect(patch).toEqual({ syncAdopted: true, syncDirty: [] });
  });

  it('keeps a value stored after the document was requested', () => {
    const patch = reconcile(customised, { 'ui.theme': 'light' }, 'u-1', ['ui.theme']);
    expect(patch).toEqual({ syncAdopted: true, syncDirty: [] });
  });

  it('gives another user the defaults plus their own values, and uploads nothing', () => {
    const local = { ...customised, syncDirty: ['nav.sidebar'] };
    const merged = { ...local, ...reconcile(local, { 'dashboard.trends_range': '7d' }, 'u-2') };
    expect(merged).toMatchObject({
      syncOwner: 'u-2',
      syncDirty: [],
      sidebarCollapsed: false,
      navPinned: [],
      dashboardTrendsRange: '7d',
    });
  });

  it('uploads the whole setup of a browser that never synced to an empty document', () => {
    const patch = reconcile({ ...customised, ...unstamped }, {}, 'u-1');
    expect(patch).toEqual({ syncOwner: 'u-1', syncAdopted: true, syncDirty: ALL_KEYS });
    expect(reconcile({ ...customised, syncAdopted: false }, {}, 'u-1').syncDirty).toEqual(ALL_KEYS);
  });

  it('uploads no default from a browser that never synced', () => {
    const fresh = defaults({ theme: usePreferencesStore.getInitialState().theme, ...unstamped });
    expect(reconcile(fresh, {}, 'u-1').syncDirty).toEqual([]);
    const patch = reconcile({ ...fresh, navPinned: ['audit'] }, {}, 'u-1');
    expect(patch.syncDirty).toEqual(['nav.sidebar']);
  });

  it('uploads no untouched layout of an older release, which lacks the widgets added since', () => {
    // What v2.10.0 persisted for a user who never opened "Customize".
    const older = (overrides: Partial<SyncState['dashboardWidgets']> = {}): SyncState => ({
      ...defaults(unstamped),
      theme: usePreferencesStore.getInitialState().theme,
      dashboardWidgets: {
        hidden: [],
        order: DASHBOARD_WIDGET_IDS.filter((id) => id !== 'needsAttention'),
        collapsed: {},
        size: {},
        ...overrides,
      },
    });
    const uploaded = (state: SyncState) => reconcile(state, {}, 'u-1').syncDirty;
    expect(uploaded(older())).toEqual([]);
    expect(uploaded(older({ collapsed: { trends: false } }))).toEqual([]);
    expect(uploaded(older({ hidden: ['trends'] }))).toEqual(['dashboard.layout']);
    expect(uploaded(older({ collapsed: { trends: true } }))).toEqual(['dashboard.layout']);
    expect(uploaded(older({ size: { trends: 'full' } }))).toEqual(['dashboard.layout']);
    expect(uploaded(older({ order: ['trends', 'recentQueries'] }))).toEqual(['dashboard.layout']);
  });

  it('uploads only what the server lacks, and applies what it has', () => {
    const local = { ...customised, ...unstamped };
    const patch = reconcile(local, { 'ui.theme': 'light' }, 'u-1');
    expect(patch.theme).toBe('light');
    expect(patch.syncDirty).toEqual(ALL_KEYS.filter((key) => key !== 'ui.theme'));
  });

  it('keeps a change made in a new browser before the first answer arrived', () => {
    const local = { ...customised, syncAdopted: false, syncDirty: ['ui.theme'] };
    const patch = reconcile(local, { ...customisedDocument, 'ui.theme': 'light' }, 'u-1');
    expect(patch).toEqual({ syncAdopted: true, syncDirty: ['ui.theme'] });
  });
});
